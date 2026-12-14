package com.example.agent;

import org.a2aproject.sdk.spec.*;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.server.AgentExecutorAdapter;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

@SpringBootApplication
public class AgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }

    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var r = delegate.convert(toolContext);
            r.values().removeIf(x -> x instanceof ExecutionContext);
            return r;
        };
    }
}


@Configuration
class A2AConfiguration {

    @Bean
    AgentCard agentCard() {
        return AgentCard
                .builder()
                .supportedInterfaces(List.of(new AgentInterface("JSONRPC", "http://localhost:8080")))
                .skills(List.of(AgentSkill.builder()
                        .id("adoptions")
                        .name("adoptions")
                        .description("adopt a dog").tags(List.of("adoptions", "dogs", "cats"))
                        .build())
                )
                .capabilities(AgentCapabilities.builder().pushNotifications(false).streaming(false).build())
                .version("0.0.1")
                .name("PoochPalace")
                .description("A dog adoption agent")
                .url("http://pooch.palace")
                .defaultInputModes(List.of(MediaType.TEXT_PLAIN_VALUE))
                .defaultOutputModes(List.of(MediaType.APPLICATION_JSON_VALUE))
                .build();
    }

    @Bean
    Agent<List<Part<?>>, List<Artifact>> agent(Graph<String, ScheduledAdoption> graph) {
        var graphAgent = GraphAgent
                .builder(graph).build();
        return ConvertingAgent
                .builder(graphAgent)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }

    @Bean
    AgentExecutorAdapter agentExecutorAdapter(Agent<List<Part<?>>, List<Artifact>> listListAgent) {
        return new AgentExecutorAdapter(listListAgent);
    }

}

@Controller
@ResponseBody
class AgentController {

    private final GraphAgent<String, ScheduledAdoption> graphAgent;

    AgentController(Graph<String, ScheduledAdoption> graph) {
        this.graphAgent = GraphAgent
                .builder(graph)
                .name("adoptions")
                .description("adopt a dog or a cat at Poooch Palace")
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))
                .build();
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> answer(@RequestParam String answer, @PathVariable String id) throws Exception {
        var runId = new RunIdentification(id, id);
        try {
            var result = this.graphAgent.resumeResult(runId, answer).output();
            return Map.of("id", id, "application", result);
        }//
        catch (InteractionRequiredException requiredException) {
            return Map.of("id", id, "question", requiredException.getPayload());
        }
    }


    @GetMapping("/adoptions")
    Map<String, Object> adopt(@RequestParam String application) throws Exception {
        var id = UUID.randomUUID().toString();
        var runId = new RunIdentification(id, id);
        try {
            var result = this.graphAgent.result(application, runId).output();
            return Map.of("id", id, "application", result);
        }//
        catch (InteractionRequiredException requiredException) {
            return Map.of("id", id, "question", requiredException.getPayload());
        }
    }


}

@Configuration
class AgentConfiguration {


    @Bean
    Graph<String, ScheduledAdoption> adoptionAgent(
            DogRepository repository,
            ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent,
            ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent
    ) {

        var found = (Predicate<DogAdoptionSuggestion>) das ->
                das.id() != null && repository.existsById(das.id());

        var identify = AgentNodes.subAgent("identify", identifyChatClientAgent);

        var refine = AgentNodes.interrupt("refine", DogAdoptionSuggestion.class, String.class,
                DogAdoptionSuggestion::reply);

        var schedule = AgentNodes.subAgent("schedule", scheduleChatClientAgent);

        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        .edge(g.start, identify)
                        .conditionalEdge(identify, refine, found.negate())
                        .edge(refine, identify)
                        .edge(identify, schedule, found, das ->
                                "schedule an appointment to pick up dog with id " + das.id())
                        .edge(schedule, g.end)
                );
    }

}

record DogAdoptionSuggestion(Integer id, String reply) {
}

record ScheduledAdoption(int dogId, Instant when) {
}

@Configuration
class ScheduleConfiguration {

    @Bean
    ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent() {
        var cc = this.scheduleChatClient(null, null);
        return ChatClientAgent
                .builder(cc)
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    ChatClient scheduleChatClient(
            ToolCallbackProvider scheduler,
            ChatClient.Builder builder) {
        return builder
                .defaultTools(scheduler)
                .build();
    }
}

@Configuration
class IdentifyConfiguration {

    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
        return QuestionAnswerAdvisor
                .builder(vectorStore)
                .promptTemplate(new PromptTemplate("""
                        
                        {query}
                        
                        Context information is below, surrounded by ---------------------
                        
                        if there's no information, then consider skills or information in the prompt to answer it.
                        
                        ---------------------
                        {question_answer_context}
                        ---------------------
                        """))
                .build();
    }

    //    @Bean
    ApplicationRunner initializePgVector(
            VectorStore vectorStore,
            DogRepository repository) {
        return a -> {
            repository.findAll().forEach(dog -> {
                var dogument = new Document("id: %s, name: %s, description: %s".formatted(
                        dog.id(), dog.name(), dog.description()));
                vectorStore.add(List.of(dogument));
            });
        };
    }

    // skills: what are some interesting facts about cats? (or dogs)
    // do u have any neurotic dogs?
    @Bean
    ToolCallback skillsTool() {
        return SkillsTool.builder()
                .addSkillsResource(new ClassPathResource("/META-INF/skills"))
                .build();
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent() {
        return ChatClientAgent
                .builder(this.identifyChatClient(null, null, null))
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    @Bean
    ChatClient identifyChatClient(
            QuestionAnswerAdvisor questionAnswerAdvisor,
            ToolCallback skillsTool, ChatClient.Builder builder) {
        return builder.clone()
                .defaultSystem("""
                        you're an assistant to help people find a dog to adopt at the Pooch Palace shelter.
                        the dogs available for adoption are in the context information. never invent dogs.
                        for general questions about pets, breeds, or why to adopt a cat or a dog,
                        always call the Skill tool to load the relevant skills first, and answer from what
                        they say, not from your general knowledge.
                        if exactly one dog in the context information matches what the person is looking for,
                        set id to that dog's id exactly as it appears in the context information, and in reply introduce the dog.
                        otherwise leave id null, and in reply describe the closest matching dogs (if any)
                        and ask a question that helps narrow it down to one.
                        """)
                .defaultAdvisors(questionAnswerAdvisor)
                .defaultTools(skillsTool)
                .build();
    }
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

record Dog(@Id int id, String name, String description) {
}

