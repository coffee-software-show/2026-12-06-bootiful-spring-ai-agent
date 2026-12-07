package com.example.assistant;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.serialization.SerializableStorage;
import org.springframework.ai.graph.Graph;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.util.Map;
import java.util.UUID;

@Configuration
class AdoptionAgentConfiguration {


    // intake
    // clarify
    // automaticApprovals
    // humanApprovals
    // scheduling

    // state the run needs after a pause. it's saved with the checkpoints, so it survives a restart
    private static final SerializableStorage.Key<AdoptionApplication> APPLICATION =
            SerializableStorage.Key.of("application", AdoptionApplication.class);

    private static final SerializableStorage.Key<Screening> SCREENING =
            SerializableStorage.Key.of("screening", Screening.class);

    /**
     * The adoption graph. Run features (checkpointing) are enabled on the agent
     * that tops the run: adoptionAgent for the HTTP flow, the ConvertingAgent
     * built in A2aServerConfiguration for the A2A flow.
     */
    @Bean
    Graph<String, ScheduledAdoption> adoptionGraph(AdoptionsFlow flow) {
        var intake = AgentNodes
                .builder("intake")
                .inputType(String.class)
                .outputType(AdoptionApplication.class)
                .action((questionFromUser, ctx) -> {
                    var application = flow.intake(questionFromUser);
                    ctx.getRoot().getStorage().set(APPLICATION, application);
                    return application;
                })
                .build();
        // pause, and ask the applicant for whatever's missing
        var clarify = AgentNodes.interrupt("clarify",
                AdoptionApplication.class, String.class, flow::clarifyingQuestion);
        // ...then combine what we knew with their answer
        var clarified = AgentNodes
                .builder("clarified")//
                .inputType(String.class)//
                .outputType(String.class)//
                .action((answer, ctx) -> flow.clarify(ctx.getRoot().getStorage().get(APPLICATION), answer))//
                .build();
        var automaticApproval = AgentNodes //
                .builder("validation")//
                .inputType(AdoptionApplication.class)//
                .outputType(Screening.class)//
                .action((application, ctx) -> {
                    var screening = flow.screen(application);
                    ctx.getRoot().getStorage().set(SCREENING, screening);
                    return screening;
                })//
                .build();
        // pause, and ask the manager
        var humanApproval = AgentNodes.interrupt("approval",
                Screening.class, String.class, flow::approvalQuestion);
        // ...then decide, from the screening and what the manager said
        var decision = AgentNodes//
                .builder("decision")//
                .inputType(String.class)//
                .outputType(Screening.class)//
                .action((reply, ctx) ->
                        flow.approve(ctx.getRoot().getStorage().get(SCREENING), reply))//
                .build();
        var scheduling = AgentNodes//
                .builder("schedule")//
                .inputType(Screening.class)//
                .outputType(ScheduledAdoption.class)//
                .action(flow::schedule)//
                .build();
        var graph = Graph//
                .builder()//
                .inputType(String.class)//
                .outputType(ScheduledAdoption.class)//
                .build(g -> g
                        // cycle: intake -> (need more answers?) -> clarify -> intake
                        .edge(g.start, intake)//
                        .conditionalEdge(intake, clarify, application -> !application.complete())//
                        .edge(clarify, clarified)//
                        .edge(clarified, intake)//
                        // we have all the information, now we act on it
                        .conditionalEdge(intake, automaticApproval, AdoptionApplication::complete)//
                        .edge(automaticApproval, humanApproval)//
                        .edge(humanApproval, decision)//
                        .conditionalEdge(decision, scheduling, Screening::approved)//
                        .edge(scheduling, g.end));
        return graph;
    }

    /**
     * The agent driving the graph over HTTP, checkpointed: this is the top-level
     * agent of the run, so it may enable the checkpoint feature.
     */
    @Bean
    GraphAgent<String, ScheduledAdoption> adoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
        return GraphAgent
                .builder(adoptionGraph)//
                .name("adoption-agent")//
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))//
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
        }//
        catch (InteractionRequiredException e) {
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
}
