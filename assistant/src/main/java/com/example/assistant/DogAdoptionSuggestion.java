package com.example.assistant;

// the model's turn in the dog search: what it says back, and the dog's id once we've landed on exactly one
record DogAdoptionSuggestion(Integer id, String reply) {

    boolean found() {
        return this.id != null;
    }
}
