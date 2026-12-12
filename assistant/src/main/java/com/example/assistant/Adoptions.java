package com.example.assistant;

import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;

import java.time.Instant;

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}
record Dog(@Id int id,  String name, String description) {
}
