package com.example.adoptions;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AdoptionsApplicationTests {

    @Test
    void schedule(@Autowired ScheduleConfiguration scheduleConfiguration) {
        var cc = scheduleConfiguration.scheduleChatClient(null, null);
        IO.println(chat(cc, "fantastic. when can i pick up dog ID #45 from the Pooch Palace location?"));
    }

    @Test
    void identify(@Autowired IdentifyConfiguration identifyConfiguration) {
        var cc = identifyConfiguration.identifyChatClient(null, null, null);
        IO.println(chat(cc, "do you have any neurotic dogs?"));
        IO.println(chat(cc, "give me some fun facts about cats?"));
    }

    private String chat(ChatClient chatClient, String q) {
        return chatClient.prompt(q).call().content();
    }
}
