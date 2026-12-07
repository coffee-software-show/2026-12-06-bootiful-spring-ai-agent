package com.example.assistant;

import java.util.List;

record Screening(AdoptionApplication application, int dogId, List<String> problems) {
    boolean approved() {
        return this.problems.isEmpty();
    }
}
