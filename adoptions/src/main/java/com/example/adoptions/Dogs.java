package com.example.adoptions;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The dogs of Pooch Palace, from the usual {@code dog} table.
 */
record Dog(@Id int id, String name, String description, String owner) {
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {

	default Optional<Dog> findByNameIgnoringCase(String name) {
		return findAll().stream().filter(dog -> dog.name().equalsIgnoreCase(name.strip())).findFirst();
	}

}

/**
 * Loads the dogs into the vector store, once, so the assistant and the behaviorist can
 * find them with RAG.
 */
@Component
class DogCatalogInitializer implements ApplicationRunner {

	private final Logger log = LoggerFactory.getLogger(getClass());

	private final DogRepository repository;

	private final VectorStore vectorStore;

	private final JdbcClient db;

	DogCatalogInitializer(DogRepository repository, VectorStore vectorStore, JdbcClient db) {
		this.repository = repository;
		this.vectorStore = vectorStore;
		this.db = db;
	}

	@Override
	public void run(ApplicationArguments args) {
		var count = this.db.sql("select count(*) from vector_store").query(Long.class).single();
		if (count > 0) {
			return;
		}
		var documents = this.repository.findAll()
			.stream()
			.map(dog -> new Document("id: %s, name: %s, description: %s".formatted(dog.id(), dog.name(),
					dog.description())))
			.toList();
		this.vectorStore.add(documents);
		this.log.info("loaded {} dogs into the vector store", documents.size());
	}

}
