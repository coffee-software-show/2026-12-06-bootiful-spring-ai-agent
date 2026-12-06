package com.example.adoptions;

import java.time.Duration;

import org.a2aproject.sdk.client.http.A2ACardResolver;
import org.a2aproject.sdk.spec.DataPart;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.a2a.client.A2ARemoteAgent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.function.SingletonSupplier;

/**
 * Prancer has an agent now. It runs in another process, possibly written by another team
 * in another language, and we talk to it over A2A, with typed records on both ends.
 * <p>
 * The agent is resolved lazily, so Pooch Palace starts even when Prancer's people aren't
 * taking calls.
 */
@Component
class PrancersRepresentation {

	private final SingletonSupplier<Agent<NegotiationRequest, Terms>> agent;

	PrancersRepresentation(@Value("${pooch-palace.prancers-agent-url}") String url) {
		this.agent = SingletonSupplier.of(() -> connect(url));
	}

	Terms negotiate(NegotiationRequest request, ExecutionContext context) {
		return this.agent.obtain().nestedResult(request, context, "prancers-agent").output();
	}

	private static Agent<NegotiationRequest, Terms> connect(String url) {
		var card = A2ACardResolver.builder().baseUrl(url).build().getAgentCard();
		return A2ARemoteAgent.builder(card)
			.inputType(NegotiationRequest.class)
			.outputConverter(Terms.class, (artifacts, context) -> {
				var part = (DataPart) artifacts.getFirst().parts().getFirst();
				return context.getJsonMapper().convertValue(part.data(), Terms.class);
			})
			.timeout(Duration.ofMinutes(2))
			.build();
	}

}
