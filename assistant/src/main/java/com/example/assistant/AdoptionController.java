package com.example.assistant;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.graph.Graph;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.util.Map;
import java.util.UUID;

@Controller
@ResponseBody
class AdoptionController {


    private final Agent<String, ScheduledAdoption> adoptionAgent;

    AdoptionController(Graph<String, ScheduledAdoption> adoptionAgent) {
        this.adoptionAgent = GraphAgent
                .builder(adoptionAgent)
                .name("agent")
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }


    @GetMapping("/adoptions")
    Map<String, Object> adopt(@RequestParam String application) {
        var id = UUID.randomUUID().toString();
        try {
            var runId = new RunIdentification(id, id);
            var result = this.adoptionAgent.result(application, runId).output();
            return Map.of("application", result, "id", id);
        } catch (InteractionRequiredException e) {
            return Map.of("id", id, "question", e.getPayload());
        }
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> answer(@RequestParam String answer, @PathVariable String id) {
        try {
            var runId = new RunIdentification(id, id);
            var result = this.adoptionAgent
                    .resumeResult(runId, answer).output();
            return Map.of("application", result, "id", id);
        }//
        catch (InteractionRequiredException e) {
            return Map.of("id", id, "question", e.getPayload());
        }
    }
}
