package com.example.assistant;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.graph.Node;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.util.StringUtils;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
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
import java.util.function.BiFunction;
import java.util.function.Function;

@Configuration
class AdoptionAgentConfiguration {

    @Bean
    GraphAgent<String, ScheduledAdoption> adoptionAgent(AdoptionsFlow flow) {

        var intake = AgentNodes //
                .builder("intake") //
                .inputType(String.class)
                .outputType(AdoptionApplication.class)
                .action(flow::intake)
                .build();

        var clarify = askHuman("clarify", AdoptionApplication.class, String.class,
                flow::clarifyingQuestion, flow::clarify);

        var rules = AgentNodes.builder("rules")
                .inputType(AdoptionApplication.class)
                .outputType(Screening.class)
                .action(flow::screen)
                .build();

        var approval = askHuman("approval", Screening.class, Screening.class,
                flow::approvalQuestion, flow::approve);

        var scheduling = AgentNodes.builder("schedule")
                .inputType(Screening.class)
                .outputType(ScheduledAdoption.class)
                .action(flow::schedule)
                .build();

        var graph = Graph.builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        // cycle: intake -> (need more answers?) -> clarify -> intake
                        .edge(g.start, intake)
                        .conditionalEdge(intake, clarify, application -> !application.complete())
                        .edge(clarify, intake)
                        // we have all the information, now we act on it
                        .conditionalEdge(intake, rules, AdoptionApplication::complete)
                        .edge(rules, approval)
                        .conditionalEdge(approval, scheduling, Screening::approved)
                        .edge(scheduling, g.end));

        return GraphAgent.builder(graph)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }

    // a node that pauses the run to ask a person something, and carries on once they answer
     static <I, O> Node<I, O> askHuman(String name, Class<I> in, Class<O> out,
                                              Function<I, String> question,
                                              BiFunction<I, String, O> answered) {
        var answerType = new ParameterizedTypeReference<String>() {
        };
        return AgentNodes//
                .builder(name) //
                .inputType(in)//
                .outputType(out)//
                .action((I input, ExecutionContext context) -> {//
                    var answer = context.consumeResumeValue(answerType);
                    if (!StringUtils.hasText(answer))
                        throw new InteractionRequiredException(question.apply(input),
                                context.getRunId(), context.getPath() + name);
                    return answered.apply(input, answer);
                })//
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
