package com.example.adoptions;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentRunResult;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryState;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Act 2, over HTTP.
 * <ul>
 * <li>{@code POST /adoptions} with the application as plain text starts a run, which
 * usually pauses for the shelter manager: the response is a {@code 202} with the
 * adoption id and the question.</li>
 * <li>{@code POST /adoptions/{id}/decision} with a {@link ManagerDecision} resumes it,
 * even after a restart.</li>
 * </ul>
 * A run that fails, say because a small model answered with prose instead of JSON, is
 * retried with the same identification: it resumes from its last checkpoint, rather than
 * starting over.
 */
@RestController
class AdoptionController {

	private final Logger log = LoggerFactory.getLogger(getClass());

	private final Agent<String, AdoptionOutcome> adoptionAgent;

	private final RetryTemplate retryTemplate = new RetryTemplate(
			RetryPolicy.builder().includes(RunException.class).maxRetries(2).delay(Duration.ZERO).build());

	AdoptionController(Agent<String, AdoptionOutcome> adoptionAgent) {
		this.adoptionAgent = adoptionAgent;
		this.retryTemplate.setRetryListener(new RetryListener() {

			@Override
			public void beforeRetry(RetryPolicy retryPolicy, Retryable<?> retryable, RetryState retryState) {
				AdoptionController.this.log.warn("the run failed ({}), resuming it from its last checkpoint",
						retryState.getLastException().getMessage());
			}

		});
	}

	@PostMapping("/adoptions")
	ResponseEntity<?> apply(@RequestBody String application) {
		var id = UUID.randomUUID().toString();
		var runId = new RunIdentification(id, id);
		return respond(id, () -> this.retryTemplate.invoke(() -> this.adoptionAgent.result(application, runId)));
	}

	@PostMapping("/adoptions/{id}/decision")
	ResponseEntity<?> decide(@PathVariable String id, @RequestBody ManagerDecision decision) {
		var runId = new RunIdentification(id, id);
		return respond(id, () -> this.retryTemplate.invoke(() -> this.adoptionAgent.resumeResult(runId, decision)));
	}

	private static ResponseEntity<?> respond(String id, Supplier<AgentRunResult<AdoptionOutcome>> run) {
		try {
			return ResponseEntity.ok(run.get().output());
		}
		catch (InteractionRequiredException awaiting) {
			return ResponseEntity.accepted().body(Map.of("adoptionId", id, "awaiting", awaiting.getPayload()));
		}
	}

}
