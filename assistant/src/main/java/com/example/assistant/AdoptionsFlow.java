package com.example.assistant;

import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

// the business logic. models may help on the inside, but what goes in and comes out is plain java
@Service
class AdoptionsFlow {

    private final DogRepository repository;

    AdoptionsFlow(DogRepository repository) {
        this.repository = repository;
    }

    // ask for whatever's missing
    String clarifyingQuestion(AdoptionApplication application) {
        return "great, %s it is! we just need a bit more: %s"
                .formatted(application.dog().name(), String.join(", ", application.missing()));
    }

    // turn the model's suggestion into a real dog from the database, or null if there's no such dog
    Dog dog(DogAdoptionSuggestion suggestion) {
        if (suggestion == null || suggestion.id() == null)
            return null;
        return this.repository.findById(suggestion.id()).orElse(null);
    }

    // the rules: plain old java. no model gets a vote here
    Screening screen(AdoptionApplication application) {
        var dog = application.dog();
        if (!dog.toleratesCats() && application.hasCats())
            return new Screening(application, "you have cats and %s does not tolerate cats.".formatted(dog.name()));
        return new Screening(application, null);
    }

    // why it didn't work out, and what to do next
    String rejection(Screening screening) {
        return screening.rejection() + " want to look at another dog?";
    }
}

// what the intake model extracts about the applicant. the dog is identified separately
record ApplicantDetails(String applicant, Boolean hasCats) {
}

// rejection is null when the application is approved
record Screening(AdoptionApplication application, String rejection) {
    boolean approved() {
        return this.rejection == null;
    }
}

record AdoptionApplication(String applicant, Dog dog, Boolean hasCats) {

    List<String> missing() {
        var missing = new ArrayList<String>();
        if (this.applicant == null || this.applicant.isBlank())
            missing.add("your name");
        if (this.hasCats == null)
            missing.add("whether you have cats");
        return missing;
    }

    boolean complete() {
        return this.missing().isEmpty();
    }
}

record ScheduledAdoption(int dogId, Instant when) {
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

// the model's turn in the dog search: what it says back, and the dog's id once we've landed on exactly one
record DogAdoptionSuggestion(Integer id, String reply) {

    boolean found() {
        return this.id != null;
    }
}

// look mom no lombok!
record Dog(@Id int id, boolean toleratesCats, String name, String description) {
}
