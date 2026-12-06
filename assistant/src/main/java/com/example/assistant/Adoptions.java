package com.example.assistant;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// act 2: agents!

// nullable on purpose: null means "the applicant hasn't told us yet"
record AdoptionApplication(String applicant, String dogName, Boolean hasCats, Boolean wearsHats) {

    List<String> missing() {
        var missing = new ArrayList<String>();
        if (this.applicant == null || this.applicant.isBlank())
            missing.add("your name");
        if (this.dogName == null || this.dogName.isBlank())
            missing.add("which dog you'd like to adopt");
        if (this.hasCats == null)
            missing.add("whether you have cats");
        if (this.wearsHats == null)
            missing.add("whether you wear hats");
        return missing;
    }

    boolean complete() {
        return this.missing().isEmpty();
    }
}

record Screening(AdoptionApplication application, int dogId, List<String> problems) {

    boolean approved() {
        return this.problems.isEmpty();
    }
}

record ManagerDecision(boolean approved, String comment) {
}

record ScheduledAdoption(int dogId, Instant when) {
}

@Configuration
class AdoptionAgentConfiguration {

    @Bean
    GraphAgent<String, ScheduledAdoption> adoptionAgent(ChatClient.Builder builder,
                                                        ToolCallbackProvider scheduler,
                                                        DogRepository repository) {

        // 1. intake: free text in, a typed application out
        var intake = AgentNodes //
                .subAgent("intake", ChatClientAgent.of(builder.clone()
                        .defaultSystem("""
                                extract the adoption application from what the applicant says.
                                if the applicant did not clearly state something, leave that field null. never guess.
                                """)
                        .build(), AdoptionApplication.class));

        // 1b. clarify: if intake came back incomplete, pause and ask the applicant for
        // what's missing, then loop back to intake with what we know plus their answer

        var answerType = new ParameterizedTypeReference<String>() {
        };

        var clarify = AgentNodes.builder("clarify")
                .inputType(AdoptionApplication.class)
                .outputType(String.class)
                .action((application, context) -> {
                    var answer = context.consumeResumeValue(answerType);
                    IO.println("in the clarify stage:" + answer);
                    if (!StringUtils.hasText(answer))
                        throw new InteractionRequiredException(
                                "thanks! we just need a bit more: " + String.join(", ", application.missing()),
                                context.getRunId(), context.getPath() + "clarify");
                    return """
                            here's what we know so far: %s
                            the applicant now adds: %s
                            """.formatted(application, answer);
                })
                .build();

        var rules = AgentNodes.builder("rules")
                .inputType(AdoptionApplication.class)
                .outputType(Screening.class)
                .action(application -> {
                    var problems = new ArrayList<String>();
                    var dog = repository.findByNameIgnoreCase(application.dogName());
                    if (dog != null) {
                        if (dog.name().equalsIgnoreCase("prancer")) {
                            if (application.hasCats())
                                problems.add("you have cats! not gonna work. REJECTED!");
                        }
                        return new Screening(application, dog.id(), problems);
                    }
                    return new Screening(application, -1, problems);
                })
                .build();


        // the manager answers in plain english; the model turns that into a typed decision
        var decisionChatClient = builder.clone()
                .defaultSystem("""
                        a shelter manager is replying to whether an applicant may adopt a dog.
                        decide if the reply approves the adoption, and capture any comment they made.
                        """)
                .build();
        var approval = AgentNodes //
                .builder("approval") //
                .inputType(Screening.class) //
                .outputType(Screening.class) //
                .action((screening, context) -> {
                    var reply = context.consumeResumeValue(answerType);
                    if (!StringUtils.hasText(reply))
                        throw new InteractionRequiredException(
                                "should %s adopt %s?".formatted(screening.application().applicant(),
                                        screening.application().dogName()),
                                context.getRunId(), context.getPath() + "approval");
                    var decision = decisionChatClient
                            .prompt(reply)
                            .call()
                            .entity(ManagerDecision.class);
                    if (decision.approved())
                        return screening;
                    return new Screening(screening.application(), screening.dogId(),
                            List.of("the manager said no: " + decision.comment()));
                })
                .build();

        var schedulingChatClient = builder.clone().defaultTools(scheduler).build();
        var scheduling = AgentNodes.builder("schedule")
                .inputType(Screening.class)
                .outputType(ScheduledAdoption.class)
                .action(screening -> {

                    var entity = schedulingChatClient
                            .prompt("""
                                    schedule a pickup of the dog with id %s for %s, then write them
                                    a two sentence welcome note that includes the pickup date.
                                    """.formatted(screening.dogId(), screening.application().applicant()))
                            .call()
                            .entity(Instant.class);
                    return new ScheduledAdoption(screening.dogId(), entity);
                })
                .build();


        var graph = Graph.builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                                // cycle: start -> intake -> ((need more answers?) -> clarify) -> end
                                .edge(g.start, intake)
                                .conditionalEdge(intake, clarify, adoptionApplication -> !adoptionApplication.complete())
                                .edge(clarify, intake) //
                                // we have all the information, now we act on it.
                                .conditionalEdge(intake, rules, adoptionApplication -> adoptionApplication.complete())
                                .edge(rules, approval)
                                .conditionalEdge(approval, scheduling, screening -> screening.approved())
                                .edge(scheduling, g.end)


//                        .conditionalEdge(intake, rules, AdoptionApplication::complete)
//                        .edge(intake, clarify)
//                        .edge(clarify, intake) // the loop
//                        .conditionalEdge(rules, approval, Screening::approved)
//                        .edge(rules, rejected)
//                        .conditionalEdge(approval, schedule, Screening::approved)
//                        .edge(approval, rejected)
//                        .edge(schedule, g.end)
//                        .edge(rejected, g.end)
                );


            /*
            // 2. the rules: plain old java. no model gets a vote here


            // 3. a human signs off: the run pauses here, and survives a restart
            var decisionType = new ParameterizedTypeReference<ManagerDecision>() {
            };
            var approval = AgentNodes.builder("approval")
                    .inputType(Screening.class)
                    .outputType(Screening.class)
                    .action((screening, context) -> {
                        var decision = context.consumeResumeValue(decisionType);
                        if (decision == null)
                            throw new InteractionRequiredException(
                                    "should %s adopt %s?".formatted(screening.application().applicant(),
                                            screening.application().dogName()),
                                    context.getRunId(), context.getPath() + "approval");
                        if (decision.approved())
                            return screening;
                        return new Screening(screening.application(), screening.dogId(),
                                List.of("the manager said no: " + decision.comment()));
                    })
                    .build();

            // 4. schedule the pickup with the MCP scheduler from act 1

            var rejected = AgentNodes.builder("rejected")
                    .inputType(Screening.class)
                    .outputType(String.class)
                    .action(screening -> "sorry, %s: %s".formatted(
                            screening.application().applicant(), screening.problems()))
                    .build();
        */
//        var graph = Graph.builder()
//                .inputType(String.class)
//                .outputType(String.class)
//                .build(g -> g
//                        .edge(g.start, intake)
//                        .conditionalEdge(intake, rules, AdoptionApplication::complete)
//                        .edge(intake, clarify)
//                        .edge(clarify, intake) // the loop
//                        .conditionalEdge(rules, approval, Screening::approved)
//                        .edge(rules, rejected)
//                        .conditionalEdge(approval, schedule, Screening::approved)
//                        .edge(approval, rejected)
//                        .edge(schedule, g.end)
//                        .edge(rejected, g.end));
//
        return GraphAgent.builder(graph)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }
}

@Controller
@ResponseBody
class AdoptionController {

    private final Agent<String, ScheduledAdoption> adoptionAgent;

    AdoptionController(GraphAgent<String, ScheduledAdoption> adoptionAgent) {
        this.adoptionAgent = adoptionAgent;
    }

    @GetMapping("/adoptions")
    Map<String, Object> adopt(@RequestParam String application) {
        var id = UUID.randomUUID().toString();
        try {
            var output = this.adoptionAgent
                    .result(application, new RunIdentification(id, id))
                    .output();
            return Map.of("application", output, "id", id);
        } catch (InteractionRequiredException e) {
            return Map.of("question", e.getPayload(), "id", id);
        }

    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> answer(@PathVariable String id, @RequestParam String answer) {
        try {
            var output = this.adoptionAgent
                    .resumeResult(new RunIdentification(id, id), answer)
                    .output();
            return Map.of("application", output, "id", id);
        } //
        catch (InteractionRequiredException e) {
            return Map.of("question", e.getPayload(), "id", id);
        }
    }
//
//    @GetMapping("/adoptions/{id}/decision")
//    Map<String, Object> decide(@PathVariable String id,
//                                            @RequestParam boolean approved,
//                                            @RequestParam String comment) {
//        var decision = new ManagerDecision(approved, comment);
//        var output = this.adoptionAgent
//                .resumeResult(new RunIdentification(id, id), decision)
//                .output();
//        return Map.of("id", id, "output", output);
//    }

/*
    @GetMapping("/adoptions/{id}/answer")
    Map<String, String> answer(@PathVariable String id, @RequestParam String answer) {
        return this.run(id, () -> this.adoptionAgent
                .resumeResult(new RunIdentification(id, id), answer)
                .output());
    }

*/
/*    @GetMapping("/adoptions/{id}/decision")
    Map<String, AdoptionApplication> decide(@PathVariable String id,
                               @RequestParam boolean approved,
                               @RequestParam String comment) {
        var decision = new ManagerDecision(approved, comment);
        return this.run(id, () -> this.adoptionAgent
                .resumeResult(new RunIdentification(id, id), decision)
                .output());
    }

    private Map<String, String> run(String id, Supplier<AdoptionApplication> run) {
        try {
            return Map.of("id", id, "result", run.get());
        } //
        catch (InteractionRequiredException waiting) {
            return Map.of("id", id, "question", (String) waiting.getPayload());
        }
    }*/
}
