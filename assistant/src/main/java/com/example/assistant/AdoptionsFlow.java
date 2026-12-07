package com.example.assistant;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

// the business logic. models may help on the inside, but what goes in and comes out is plain java
@Service
class AdoptionsFlow {

    private final DogRepository repository;

    AdoptionsFlow(DogRepository repository) {
        this.repository = repository;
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
        if (dog.name().equalsIgnoreCase("prancer") && (application.hasCats() != null && application.hasCats()))
            problems.add("you have cats! not gonna work. REJECTED!");
        return new Screening(application, dog.id(), problems);
    }


    Screening approve(Screening screening) {
        if (screening.approved())
            return screening;
        return new Screening(
                screening.application(), screening.dogId(), List.of("the manager said no"));
    }
}

