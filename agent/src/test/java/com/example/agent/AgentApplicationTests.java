package com.example.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AgentApplicationTests {

    @Test
    void schedule(@Autowired ScheduleConfiguration scheduleConfiguration) {
        var chatClient = scheduleConfiguration.scheduleChatClient(null, null);
        IO.println(this.chat(chatClient, "fantastic. when can i pick up dog ID #45 from the Pooch Palace location?"));
    }

    @Test
    void identify(@Autowired IdentifyConfiguration identifyConfiguration) {
        var identifyChatClient = identifyConfiguration
                .identifyChatClient(null, null, null);
        IO.println(this.chat(identifyChatClient, "do you have any neurotic dogs?"));
        IO.println(this.chat(identifyChatClient, "tell me interesting facts about cats"));
    }

    private String chat(ChatClient cc, String prompt) {
        return cc.prompt(prompt).call().content();
    }

}
