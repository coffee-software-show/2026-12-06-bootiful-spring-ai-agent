package com.example.assistant;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

// the business logic. models may help on the inside, but what goes in and comes out is plain java
@Service
class AdoptionsFlow {

    private final DogRepository repository;

    private final ChatClient intakeChatClient;

    private final ChatClient decisionChatClient;

    private final ChatClient schedulingChatClient;

    AdoptionsFlow(DogRepository repository, ChatClient.Builder builder, ToolCallbackProvider scheduler) {
        this.repository = repository;
        this.intakeChatClient = builder.clone()
                .defaultSystem("""
                        extract the adoption application from what the applicant says.
                        if the applicant did not clearly state something, leave that field null. never guess.
                        """)
                .build();
        this.decisionChatClient = builder.clone()
                .defaultSystem("""
                        a shelter manager is replying to whether an applicant may adopt a dog.
                        decide if the reply approves the adoption, and capture any comment they made.
                        """)
                .build();
        this.schedulingChatClient = builder.clone()
                .defaultTools(scheduler)
                .build();
    }

    // turn the applicant's words into a typed application
    AdoptionApplication intake(String text) {
        return this.intakeChatClient
                .prompt(text)
                .call()
                .entity(AdoptionApplication.class);
    }

    // ask for whatever's missing...
    String clarifyingQuestion(AdoptionApplication application) {
        return "thanks! we just need a bit more: " + String.join(", ", application.missing());
    }

    // ...then combine what we know with the applicant's answer
    String clarify(AdoptionApplication application, String answer) {
        return """
                here's what we know so far: %s
                the applicant now adds: %s
                """.formatted(application, answer);
    }

    // the rules: plain old java. no model gets a vote here
    Screening screen(AdoptionApplication application) {
        var problems = new ArrayList<String>();
        var dog = this.repository.findByNameIgnoreCase(application.dogName());
        if (dog == null)
            return new Screening(application, -1, problems);
        if (dog.name().equalsIgnoreCase("prancer") && application.hasCats())
            problems.add("you have cats! not gonna work. REJECTED!");
        return new Screening(application, dog.id(), problems);
    }

    // a human signs off, in plain english
    String approvalQuestion(Screening screening) {
        return "should %s adopt %s?".formatted(screening.application().applicant(),
                screening.application().dogName());
    }

    Screening approve(Screening screening, String reply) {
        var decision = this.decisionChatClient
                .prompt(reply)
                .call()
                .entity(ManagerDecision.class);
        Assert.notNull(decision, "decision is null");
        if (decision.approved())
            return screening;
        return new Screening(screening.application(), screening.dogId(),
                List.of("the manager said no: " + decision.comment()));
    }

    // book the pickup with the MCP scheduler from act 1
    ScheduledAdoption schedule(Screening screening) {
        var when = this.schedulingChatClient
                .prompt("schedule a pickup of the dog with id %s for %s. reply with the pickup time."
                        .formatted(screening.dogId(), screening.application().applicant()))
                .call()
                .entity(Instant.class);
        return new ScheduledAdoption(screening.dogId(), when);
    }
}

record AdoptionApplication(String applicant, String dogName, Boolean hasCats) {

    List<String> missing() {
        var missing = new ArrayList<String>();
        if (this.applicant == null || this.applicant.isBlank())
            missing.add("your name");
        if (this.dogName == null || this.dogName.isBlank())
            missing.add("which dog you'd like to adopt");
        if (this.hasCats == null)
            missing.add("whether you have cats");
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
