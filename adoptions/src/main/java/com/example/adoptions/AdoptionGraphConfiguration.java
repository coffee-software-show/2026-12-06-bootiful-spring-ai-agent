package com.example.adoptions;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.SelectionPolicy;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.graph.builtins.ToolCallLoop;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ParameterizedTypeReference;

/**
 * Act 2: adopting Prancer, properly.
 *
 * <pre>
 * intake -> vetting (behaviorist | home inspector | references, in parallel)
 *        -> Prancer Compatibility Act (plain Java)
 *        -> manager approval (pauses the run for a human)
 *        -> negotiation with Prancer's agent (over A2A, Prancer only)
 *        -> pickup race (first provider with a slot this week wins)
 *        -> finalizer (the only agent allowed to adopt)
 * </pre>
 *
 * Any step can reject the application, which ends the run with the reasons.
 */
@Configuration
class AdoptionGraphConfiguration {

	private static final String PRANCER = "Prancer";

	@Bean
	GraphAgent<String, AdoptionOutcome> adoptionAgent(ChatClient.Builder builder, ChatModel chatModel,
			VectorStore vectorStore, DogRepository dogs, LandlordRegistry landlords, AdoptionTools adoptionTools,
			PrancersRepresentation prancersAgent, @Value("${pooch-palace.checkpoints}") File checkpoints) {

		// 1. Intake: free text in, a typed application out
		var intake = AgentNodes.subAgent("intake",
				ChatClientAgent.builder(builder.clone().defaultSystem("""
						You work the front desk at Pooch Palace, a dog adoption agency.
						Extract the adoption application from what the applicant says.
						Only answer true for a boolean if the applicant clearly says so.
						""").build()).outputType(AdoptionApplication.class).name("intake").build());

		// 2. The vetting panel, in parallel, each on a forked conversation
		var behaviorist = reviewer("behaviorist",
				ChatClientAgent.builder(builder.clone().defaultSystem("""
						You are the Pooch Palace behaviorist. You know every dog's case file.
						Judge whether the applicant's household suits the temperament of the dog they asked for.
						Every dog deserves a home, even a difficult one. Answer FAIL only if the household has
						something the dog's case file specifically says it can't live with, CONCERN if the dog
						will be a handful, and PASS otherwise. Set the reviewer to "behaviorist".
						""").defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore).build()).build())
					.outputType(Assessment.class)
					.build());
		var homeInspector = reviewer("home-inspector", ModelGraphAgent
			.builder(ToolCallLoop.builder().inputType(String.class).outputType(Assessment.class).build(), chatModel)
			.instructions("""
					You are the Pooch Palace home inspector. Judge whether the home is suitable for a dog:
					space, stairs, yard, and who else lives there. Set the reviewer to "home inspector".
					""")
			.build());
		var references = reviewer("references",
				ChatClientAgent.builder(builder.clone().defaultSystem("""
						You check references for Pooch Palace. Ask the landlord registry about the applicant,
						then judge whether they are a responsible person. Set the reviewer to "references".
						""").defaultTools(landlords).build()).outputType(Assessment.class).build());
		var panel = AgentNodes.parallel("panel", List.of(behaviorist, homeInspector, references),
				SelectionPolicy.all());
		var vetting = AgentNodes.builder("vetting")
			.inputType(AdoptionApplication.class)
			.outputType(Vetting.class)
			.action((application, context) -> new Vetting(application, panel.execute(application, context)))
			.requireContext(panel.getContextType())
			.build();

		// 3. The Prancer Compatibility Act: no model, just rules
		var compatibilityAct = AgentNodes.builder("compatibility-act")
			.inputType(Vetting.class)
			.outputType(Screening.class)
			.action(v -> CompatibilityAct.screen(v, dogs.findByNameIgnoringCase(v.application().dogName())))
			.build();

		// 4. A human signs off: the run pauses here, and survives a restart while it waits
		ParameterizedTypeReference<ManagerDecision> decisionType = ParameterizedTypeReference
			.forType(ManagerDecision.class);
		var managerApproval = AgentNodes.builder("manager-approval")
			.inputType(Screening.class)
			.outputType(Approval.class)
			.action((screening, context) -> {
				ManagerDecision decision = context.consumeResumeValue(decisionType);
				if (decision != null) {
					return new Approval(screening, decision);
				}
				var application = screening.application();
				var request = new ApprovalRequest(context.getRunId().runId(), application.applicantName(),
						application.dogName(), screening.assessments(),
						"Should %s adopt %s?".formatted(application.applicantName(), application.dogName()));
				throw new InteractionRequiredException(request, context.getRunId(),
						context.getPath() + "manager-approval");
			})
			.build();

		// 5. Prancer's agent, in another process, has terms
		var negotiation = AgentNodes.builder("negotiation")
			.inputType(Approval.class)
			.outputType(Negotiation.class)
			.action((approval, context) -> new Negotiation(approval,
					prancersAgent.negotiate(NegotiationRequest.of(approval.screening().application()), context)))
			.build();

		// 6. The pickup race: the first provider with a slot this week wins
		var race = AgentNodes.parallel("pickup-race",
				List.of(pickupProvider("shelter-pickup", Duration.ofSeconds(4), 5),
						pickupProvider("pet-taxi", Duration.ofSeconds(1), 9),
						pickupProvider("doggy-courier", Duration.ofSeconds(2), 2)),
				SelectionPolicy.<PickupOption>firstMatching(option -> option.when()
					.isBefore(Instant.now().plus(7, ChronoUnit.DAYS))).withTimeout(Duration.ofSeconds(10)));
		var pickup = AgentNodes.builder("pickup")
			.inputType(Negotiation.class)
			.outputType(Scheduled.class)
			.action((negotiated, context) -> new Scheduled(negotiated,
					race.execute(negotiated, context).stream().filter(Objects::nonNull).findFirst().orElseThrow()))
			.build();

		// 7. The finalizer: the only agent holding the adopt tool
		var finalizer = ChatClientAgent.builder(builder.clone().defaultSystem("""
				You finalize adoptions at Pooch Palace. First, use the adopt tool to record the adoption.
				Then write a short, warm welcome letter to the new owner. Mention the pickup provider and
				time, and any conditions the dog's representation insisted on.
				""").defaultTools(adoptionTools).build()).name("finalizer").build();
		var finalize = AgentNodes.builder("finalize")
			.inputType(Scheduled.class)
			.outputType(AdoptionOutcome.class)
			.action((scheduled, context) -> {
				var negotiated = scheduled.negotiation();
				var screening = negotiated.approval().screening();
				var application = screening.application();
				// The manager may have taken hours: check again, without a model
				var owner = dogs.findById(screening.dogId()).map(Dog::owner).orElse(null);
				if (owner != null) {
					return AdoptionOutcome.rejected(new Rejection(application.applicantName(), application.dogName(),
							List.of("%s was adopted by %s while the paperwork was pending"
								.formatted(application.dogName(), owner))));
				}
				var prompt = """
						Dog id: %s
						Dog name: %s
						New owner: %s
						Pickup: %s at %s
						Conditions: %s
						""".formatted(screening.dogId(), application.dogName(), application.applicantName(),
						scheduled.pickup().provider(), scheduled.pickup().when(), negotiated.terms().conditions());
				var letter = finalizer.nestedResult(prompt, context, "finalizer", ExecutionContextPropagation.ISOLATED)
					.output();
				return new AdoptionOutcome(true, application.applicantName(), application.dogName(), List.of(),
						negotiated.terms(), scheduled.pickup(), letter);
			})
			.build();

		var rejected = AgentNodes.builder("rejected")
			.inputType(Rejection.class)
			.outputType(AdoptionOutcome.class)
			.action(AdoptionOutcome::rejected)
			.build();

		var graph = Graph.builder()
			.inputType(String.class)
			.outputType(AdoptionOutcome.class)
			.build(g -> g.edge(g.start, intake)
				.edge(intake, vetting)
				.edge(vetting, compatibilityAct)
				.edge(compatibilityAct, managerApproval, Screening::passed, null)
				.edge(compatibilityAct, rejected, null,
						s -> new Rejection(s.application().applicantName(), s.application().dogName(),
								s.violations()))
				.edge(managerApproval, rejected, a -> !a.decision().approved(),
						a -> new Rejection(a.screening().application().applicantName(),
								a.screening().application().dogName(),
								List.of("The shelter manager said no: " + a.decision().comment())))
				.edge(managerApproval, negotiation, a -> a.screening().application().dogName().equalsIgnoreCase(PRANCER),
						null)
				.edge(managerApproval, pickup, null, a -> new Negotiation(a, Terms.notRequired()))
				.edge(negotiation, pickup, n -> n.terms().accepted(), null)
				.edge(negotiation, rejected, null,
						n -> new Rejection(n.application().applicantName(), n.application().dogName(),
								List.of("Prancer's agent declined: " + n.terms().statement())))
				.edge(pickup, finalize)
				.edge(finalize, g.end)
				.edge(rejected, g.end));

		return GraphAgent.builder(graph)
			.name("pooch-palace-adoptions")
			.enable(new CheckpointFeature(new FileCheckpointStore(checkpoints)))
			.build();
	}

	/**
	 * Adapts a reviewer agent, which takes text, to a node of the vetting panel, which
	 * takes the typed application.
	 */
	private static Node<AdoptionApplication, Assessment> reviewer(String name, Agent<String, Assessment> agent) {
		return AgentNodes.builder(name)
			.inputType(AdoptionApplication.class)
			.outputType(Assessment.class)
			.action((application, context) -> agent
				.nestedResult(application.describe(), context, name, ExecutionContextPropagation.FORKED)
				.output())
			.build();
	}

	/**
	 * A pickup provider: no model, just a (simulated) slow partner system.
	 */
	private static Node<Negotiation, PickupOption> pickupProvider(String name, Duration latency, int daysOut) {
		return AgentNodes.builder(name).inputType(Negotiation.class).outputType(PickupOption.class).action(n -> {
			try {
				Thread.sleep(latency);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(name + " was cancelled: another provider won the race", ex);
			}
			return new PickupOption(name, Instant.now().plus(daysOut, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS));
		}).build();
	}

}
