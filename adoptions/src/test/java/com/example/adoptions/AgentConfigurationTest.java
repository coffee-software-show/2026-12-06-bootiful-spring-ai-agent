package com.example.adoptions;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AgentConfigurationTest {

    @Test
    void schedule(@Autowired ScheduleConfiguration scheduleConfiguration) {
        var scheduler = scheduleConfiguration.scheduleChatClient(null, null);
        IO.println(result(scheduler, "fantastic. when can i pick " +
                "up Prancer (dog ID # 45) from a Pooch Palace location?"));
    }

    @Test
    void identify(@Autowired IdentifyConfiguration configuration) throws Exception {
        var cc = configuration.identifyChatClient(null, null, null);
        IO.println(result(cc, "do you have any neurotic dogs?"));
        IO.println(result(cc, "what information do you have about cats?"));
    }

    private String result(ChatClient cc, String input) {
        return cc.prompt(input).call().content();
    }
}