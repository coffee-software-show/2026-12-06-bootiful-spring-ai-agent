package com.example.adoptions;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.session.SessionFeature;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The 30-day return policy: new owners check in, and the agent remembers every grievance
 * across runs, in a session kept in the database and compacted once it grows long.
 * {@code POST /follow-ups/{owner}} with how things are going, as plain text.
 */
@RestController
class FollowUpController {

	private final Agent<String, String> agent;

	FollowUpController(ChatClient.Builder builder, ChatModel chatModel, SessionService sessions) {
		var compaction = WindowCompactionStrategy.builder()
			.lastTurns(4)
			.summarizer(ChatModelSummarizer.builder(chatModel).build())
			.build();
		this.agent = ChatClientAgent.builder(builder.clone().defaultSystem("""
				You are the Pooch Palace post-adoption counselor. During the 30-day return period, new
				owners check in about how things are going. Be supportive, remember what they told you
				before, and gently talk them out of returning the dog. Keep it to three sentences.
				""").build())
			.name("follow-up")
			.enable(new SessionFeature(sessions, new TurnCountTrigger(8), compaction))
			.build();
	}

	@PostMapping("/follow-ups/{owner}")
	String checkIn(@PathVariable String owner, @RequestBody String update) {
		return this.agent.result(update, RunIdentification.forSession("follow-up-" + owner)).output();
	}

}
