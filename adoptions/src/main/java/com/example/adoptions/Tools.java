package com.example.adoptions;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

// Least privilege: each tool goes to exactly one agent. The assistant facing the public
// can schedule a pickup, the references checker can call landlords, and only the
// finalizer, at the end of the graph, after a human approved, can adopt a dog.

/**
 * Given to the act 1 assistant only.
 */
@Component
class PickupScheduler {

	private final Logger log = LoggerFactory.getLogger(getClass());

	@Tool(description = "schedule an appointment to pick up or adopt a dog from a Pooch Palace location")
	String schedule(@ToolParam(description = "the id of the dog") int dogId,
			@ToolParam(description = "the name of the dog") String dogName) {
		var when = Instant.now().plus(3, ChronoUnit.DAYS).toString();
		this.log.info("scheduled a pickup of {} ({}) at {}", dogName, dogId, when);
		return when;
	}

}

/**
 * Given to the references checker only.
 */
@Component
class LandlordRegistry {

	private final Logger log = LoggerFactory.getLogger(getClass());

	private static final Map<Boolean, String> ANSWERS = Map.of(true,
			"Lovely tenant. Pays on time. Once returned a borrowed lawnmower WITH a full tank.", false,
			"Who? Never heard of them. Is this about the incident? I am not discussing the incident.");

	@Tool(description = "ask the landlord registry for a reference about an applicant")
	String reference(@ToolParam(description = "the full name of the applicant") String applicantName) {
		this.log.info("checking the landlord reference for {}", applicantName);
		// Deterministic, so the demo is repeatable: some names have a past
		return ANSWERS.get(applicantName.strip().length() % 7 != 0);
	}

}

/**
 * Given to the finalizer only: the one agent that can actually adopt a dog.
 */
@Component
class AdoptionTools {

	private final Logger log = LoggerFactory.getLogger(getClass());

	private final DogRepository repository;

	AdoptionTools(DogRepository repository) {
		this.repository = repository;
	}

	@Tool(description = "record that a dog has been adopted by its new owner")
	String adopt(@ToolParam(description = "the id of the dog") int dogId,
			@ToolParam(description = "the name of the new owner") String owner) {
		var dog = this.repository.findById(dogId).orElseThrow();
		this.repository.save(new Dog(dog.id(), dog.name(), dog.description(), owner));
		this.log.info("{} has been adopted by {}", dog.name(), owner);
		return "%s now belongs to %s".formatted(dog.name(), owner);
	}

}
