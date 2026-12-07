package com.example.assistant;

import org.springframework.data.repository.ListCrudRepository;

interface DogRepository extends ListCrudRepository<Dog, Integer> {

    Dog findByNameIgnoreCase(String name);
}
