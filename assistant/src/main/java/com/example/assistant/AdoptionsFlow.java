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

    // ask for whatever's missing...
    String clarifyingQuestion(AdoptionApplication application) {
        var dog = application.dog() == null ? "" : "great, %s it is! ".formatted(application.dog().name());
        return dog + "we just need a bit more: " + String.join(", ", application.missing());
    }

    // fold what the model extracted from the latest answer into what we already had
    AdoptionApplication merge(AdoptionApplication application, ApplicantDetails details) {
        return new AdoptionApplication(
                details.applicant() != null && !details.applicant().isBlank() ? details.applicant() : application.applicant(),
                application.dog(),
                details.hasCats() != null ? details.hasCats() : application.hasCats());
    }

    // ...then combine what we know with the applicant's answer
    String clarify(AdoptionApplication application, String answer) {
        return """
                here's what we know so far: %s
                the applicant now adds: %s
                """.formatted(application, answer);
    }

    // turn the model's suggestion into a real dog from the database, or null if there's no such dog
    Dog dog(DogAdoptionSuggestion suggestion) {
        if (suggestion == null || suggestion.id() == null)
            return null;
        return this.repository.findById(suggestion.id()).orElse(null);
    }

    // the rules: plain old java. no model gets a vote here
    Screening screen(AdoptionApplication application) {
        var problems = new ArrayList<String>();
        var dog = application.dog();
        if (dog.name().equalsIgnoreCase("prancer") && (application.hasCats() != null && application.hasCats()))
            problems.add("you have cats! not gonna work. REJECTED!");
        return new Screening(application, dog.id(), problems);
    }


    Screening approve(Screening screening) {
        if (screening.approved())
            return screening;
        var problems = new ArrayList<>(screening.problems());
        problems.add("the manager said no");
        return new Screening(screening.application(), screening.dogId(), List.copyOf(problems));
    }
}

// what the intake model extracts about the applicant. the dog is identified separately
record ApplicantDetails(String applicant, Boolean hasCats) {
}

record Screening(AdoptionApplication application, int dogId, List<String> problems) {
    boolean approved() {
        return this.problems.isEmpty();
    }
}

record AdoptionApplication(String applicant, Dog dog, Boolean hasCats) {

    List<String> missing() {
        var missing = new ArrayList<String>();
        if (this.applicant == null || this.applicant.isBlank())
            missing.add("your name");
        if (this.dog == null)
            missing.add("which dog you'd like to adopt");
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
record Dog(@Id int id, String name, String description) {
}
