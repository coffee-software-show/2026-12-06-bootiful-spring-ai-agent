package com.example.assistant;

import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;

import java.time.Instant;

// the model's turn in the dog search: what it says back, and the dog's id once we've landed on exactly one
record DogAdoptionSuggestion(Integer id, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

// look mom no lombok!
record Dog(@Id int id, boolean toleratesCats, String name, String description) {
}
