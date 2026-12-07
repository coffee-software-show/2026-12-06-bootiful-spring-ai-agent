package com.example.assistant;

import java.util.ArrayList;
import java.util.List;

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
