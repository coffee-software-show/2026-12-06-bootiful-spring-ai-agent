package com.example.assistant;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;
import java.util.UUID;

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
        catch (RunException e) {
            return this.rejectedOrRethrow(e, id);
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
        catch (RunException e) {
            return this.rejectedOrRethrow(e, id);
        }
    }

    private Map<String, Object> rejectedOrRethrow(RunException e, String id) {
        if (e.getCause() instanceof AdoptionRejectedException rejected)
            return Map.of("rejected", rejected.screening(), "id", id);
        throw e;
    }
}
