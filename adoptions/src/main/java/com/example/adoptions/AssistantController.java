package com.example.adoptions;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Act 1, unchanged: a {@link ChatClient} with a system prompt, memory, RAG and a tool.
 * "Do you have any neurotic dogs?", then "fine, when can I pick him up?".
 */
@RestController
class AssistantController {

	private final ChatClient ai;

	AssistantController(ChatClient.Builder builder, ChatMemory memory, VectorStore vectorStore,
			PickupScheduler scheduler) {
		this.ai = builder.defaultSystem("""
				You are an AI powered assistant to help people adopt a dog from the adoption agency named
				Pooch Palace with locations in Antwerp, Seoul, Tokyo, Singapore, Paris, Mumbai, New Delhi,
				Barcelona, San Francisco, and London. Information about the dogs available will be
				presented below. If there is no information, then return a polite response suggesting we
				don't have any dogs available. If somebody wants to adopt or pick up a dog, use the
				scheduling tool to get an appointment, and tell them when it is. If they don't name the
				dog, they mean the one you were just talking about.
				""")
			.defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build(),
					QuestionAnswerAdvisor.builder(vectorStore).build())
			.defaultTools(scheduler)
			.build();
	}

	@GetMapping("/{user}/assistant")
	String ask(@PathVariable String user, @RequestParam String question) {
		return this.ai.prompt()
			.user(question)
			.advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, user))
			.call()
			.content();
	}

}
