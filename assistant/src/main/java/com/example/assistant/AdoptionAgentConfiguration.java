package com.example.assistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.serialization.SerializableStorage;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.File;
import java.util.HashMap;
import java.util.List;

@Configuration
class AdoptionAgentConfiguration {

    private final Logger log = LoggerFactory.getLogger(getClass());


    // identify (rag + skills, loops via refine until we land on a dog)
    //   -> intake (loops via clarify until we have name + cats)
    //   -> automatic approval -> decision -> scheduling

    // state the run needs after a pause. it's saved with the checkpoints, so it survives a restart
    private static final SerializableStorage.Key<Dog> DOG =
            SerializableStorage.Key.of("dog", Dog.class);

    // the whole conversation so far: follow-ups like "the second one" or "no cats" only make sense in context
    private static final SerializableStorage.Key<String> CONVERSATION =
            SerializableStorage.Key.of("conversation", String.class);

    private static final SerializableStorage.Key<AdoptionApplication> APPLICATION =
            SerializableStorage.Key.of("application", AdoptionApplication.class);

    /**
     * Step one: find the dog. RAG over the dogs in the shelter (QuestionAnswerAdvisor)
     * plus the Pooch Palace skills (breed info) so the applicant can describe the dog
     * however they like and we still land on a concrete dog id.
     */
    @Bean
    ChatClient dogIdentificationChatClient(ToolCallback skillsTool, ChatClient.Builder builder, QuestionAnswerAdvisor qa) {
        return builder.clone()
                .defaultTools(skillsTool)
                .defaultAdvisors(qa)
                .defaultSystem("""
                        you help people find a dog to adopt at the Pooch Palace shelter.
                        the dogs available for adoption are in the context information. never invent dogs.
                        for general questions about pets, breeds, or why to adopt a cat or a dog,
                        always load the relevant skills first and answer from what they say.
                        if exactly one dog in the context information matches what the person is looking for,
                        set id to that dog's id exactly as it appears in the context information, and in reply introduce the dog.
                        otherwise leave id null, and in reply describe the closest matching dogs (if any)
                        and ask a question that helps narrow it down to one.
                        """)
                .build();
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent(ChatClient dogIdentificationChatClient) {
        return ChatClientAgent
                .<String>builder(dogIdentificationChatClient)
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    /**
     * Step two: the rest of the application. The dog is already known, so this
     * client only extracts facts about the applicant from their answers. No RAG, no tools.
     */
    @Bean
    ChatClient intakeChatClient(ChatClient.Builder builder) {
        return builder.clone()
                .defaultSystem("""
                        below is a conversation between a dog shelter and someone adopting a dog.
                        extract the applicant's name and whether they have cats, from the applicant's lines only.
                        read each answer in light of the shelter's question just before it.
                        if the applicant did not clearly state something, leave that field null. never guess.
                        """)
                .build();
    }

    @Bean
    ChatClientAgent<String, ApplicantDetails> intakeAgent(ChatClient intakeChatClient) {
        return ChatClientAgent
                .<String>builder(intakeChatClient)
                .outputType(ApplicantDetails.class)
                .build();
    }

    /**
     * A dedicated ChatClient for the scheduling step with the MCP scheduler tool only.
     * No RAG, no session memory — just the tool needed to book the pickup.
     */
    @Bean
    ChatClient schedulingChatClient(ChatClient.Builder builder,
                                    org.springframework.ai.tool.ToolCallbackProvider scheduler) {
        return builder.clone()
                .defaultTools(scheduler)
                .defaultSystem("""
                        you book dog adoption pickups using the scheduling tool.
                        schedule a pickup and reply with the pickup time.
                        """)
                .build();
    }

    /**
     * Nested agent runs put the in-process ExecutionContext into the tool context.
     * The default converter copies tool context into the MCP request's _meta, and
     * the ExecutionContext (with its parent chain) can't be serialized, so the tool
     * call fails and the model invents a pickup time. Keep it out of _meta.
     */
    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        var delegate = ToolContextToMcpMetaConverter.defaultConverter();
        return toolContext -> {
            var meta = new HashMap<>(delegate.convert(toolContext));
            meta.values().removeIf(value -> value instanceof ExecutionContext);
            return meta;
        };
    }

    /**
     * The scheduling ChatClientAgent backed by the MCP-tool ChatClient.
     * Takes a String prompt and produces a ScheduledAdoption.
     */
    @Bean
    ChatClientAgent<String, ScheduledAdoption> schedulingAgent(ChatClient schedulingChatClient) {
        return ChatClientAgent
                .<String>builder(schedulingChatClient)
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    Graph<String, ScheduledAdoption> adoptionGraph(
            AdoptionsFlow flow,
            ChatClientAgent<String, DogAdoptionSuggestion> dogIdentificationAgent,
            ChatClientAgent<String, ApplicantDetails> intakeAgent,
            ChatClientAgent<String, ScheduledAdoption> schedulingAgent) {

        // Identify: rag + skills over the conversation so far. lands on a dog, or asks a narrowing question
        var identify = AgentNodes
                .builder("identify")
                .inputType(String.class)
                .outputType(DogAdoptionSuggestion.class)
                .action((turn, ctx) -> {
                    var storage = ctx.getRoot().getStorage();
                    var search = storage.getOrDefault(CONVERSATION, "") + "applicant: " + turn + "\n";
                    var suggestion = dogIdentificationAgent.nestedResult(search, ctx, "identify").output();
                    var dog = flow.dog(suggestion);
                    this.log.info("identify [{}] -> {} ({})", turn, dog, suggestion.reply());
                    storage.set(CONVERSATION, search + "shelter: " + suggestion.reply() + "\n");
                    if (dog == null)
                        return new DogAdoptionSuggestion(null, suggestion.reply());
                    storage.set(DOG, dog);
                    return suggestion;
                })
                .build();
        // no single dog yet: show what we found, ask, and search again with their answer
        var refine = AgentNodes.interrupt("refine",
                DogAdoptionSuggestion.class, String.class, DogAdoptionSuggestion::reply);
        // Intake: we have the dog. start the application around it
        var intake = AgentNodes
                .builder("intake")
                .inputType(DogAdoptionSuggestion.class)
                .outputType(AdoptionApplication.class)
                .action((_, ctx) -> {
                    var storage = ctx.getRoot().getStorage();
                    // people sometimes volunteer their name or cats while searching. keep it
                    var details = intakeAgent.nestedResult(storage.get(CONVERSATION), ctx, "intake").output();
                    var application = flow.merge(new AdoptionApplication(null, storage.get(DOG), null), details);
                    storage.set(APPLICATION, application);
                    return application;
                })
                .build();
        // pause, and ask the applicant for whatever's missing
        var clarify = AgentNodes.interrupt("clarify",
                AdoptionApplication.class, String.class, flow::clarifyingQuestion);
        // clarify can't touch storage, so the question it asked is rebuilt from the application when the answer arrives
        // ...then fold their answer into what we already know
        var clarified = AgentNodes
                .builder("clarified")//
                .inputType(String.class)//
                .outputType(AdoptionApplication.class)//
                .action((answer, ctx) -> {
                    var storage = ctx.getRoot().getStorage();
                    var application = storage.get(APPLICATION);
                    var conversation = storage.get(CONVERSATION)
                            + "shelter: " + flow.clarifyingQuestion(application) + "\n"
                            + "applicant: " + answer + "\n";
                    storage.set(CONVERSATION, conversation);
                    var details = intakeAgent.nestedResult(conversation, ctx, "clarified").output();
                    var merged = flow.merge(application, details);
                    storage.set(APPLICATION, merged);
                    return merged;
                })//
                .build();
        var automaticApproval = AgentNodes //
                .builder("validation")//
                .inputType(AdoptionApplication.class)//
                .outputType(Screening.class)//
                .action((application, _) -> flow.screen(application))//
                .build();
        // ...then decide, from the screening and what the manager said
        var decision = AgentNodes//
                .builder("decision")//
                .inputType(Screening.class)//
                .outputType(Screening.class)//
                .action((screening, _) -> flow.approve(screening))//
                .build();
        // Scheduling: ChatClientAgent with MCP scheduler tool
        var scheduling = AgentNodes
                .builder("schedule")
                .inputType(Screening.class)
                .outputType(ScheduledAdoption.class)
                .action((screening, ctx) -> {
                    var prompt = "schedule a pickup of the dog with id %s for %s. reply with the pickup time."
                            .formatted(screening.application().dog().id(), screening.application().applicant());
                    return schedulingAgent.nestedResult(prompt, ctx, "schedule").output();
                })
                .build();
        // rejected: there's nothing to schedule, so end the run with the reasons
        var rejected = AgentNodes
                .builder("rejected")
                .inputType(Screening.class)
                .outputType(ScheduledAdoption.class)
                .action((screening, _) -> {
                    throw new AdoptionRejectedException(screening);
                })
                .build();
        return Graph//
                .builder()//
                .inputType(String.class)//
                .outputType(ScheduledAdoption.class)//
                .build(g -> g
                        // cycle: identify -> (no single dog yet?) -> refine -> identify
                        .edge(g.start, identify)//
                        .conditionalEdge(identify, refine, suggestion -> !suggestion.found())//
                        .edge(refine, identify)//
                        .conditionalEdge(identify, intake, DogAdoptionSuggestion::found)//
                        // cycle: intake -> clarify -> clarified -> (still missing something?) -> clarify
                        .conditionalEdge(intake, clarify, application -> !application.complete())//
                        .edge(clarify, clarified)//
                        .conditionalEdge(clarified, clarify, application -> !application.complete())//
                        // we have all the information, now we act on it
                        .conditionalEdge(intake, automaticApproval, AdoptionApplication::complete)//
                        .conditionalEdge(clarified, automaticApproval, AdoptionApplication::complete)//
                        .edge(automaticApproval, decision)//
                        .conditionalEdge(decision, scheduling, Screening::approved)//
                        .conditionalEdge(decision, rejected, screening -> !screening.approved())//
                        .edge(rejected, g.end)//
                        .edge(scheduling, g.end));
    }

    /**
     * The agent driving the graph over HTTP, checkpointed: this is the top-level
     * agent of the run, so it may enable the checkpoint feature.
     */
    @Bean
    GraphAgent<String, ScheduledAdoption> adoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
        return GraphAgent
                .builder(adoptionGraph)//
                .name("adoption-agent")//
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))//
                .build();
    }

    //    @Bean
    ApplicationRunner pgVectorInitialzation(VectorStore vectorStore,
                                            DogRepository repository) {
        return _ -> repository
                .findAll()
                .forEach(dog -> {
                    var dogument = new Document("id: %s, name: %s, description: %s".formatted(
                            dog.id(), dog.name(), dog.description()
                    ));
                    vectorStore.add(List.of(dogument));
                });
    }

    @Bean
    ToolCallback skillsTool() {
        return SkillsTool
                .builder()
                .addSkillsResource(new ClassPathResource("/META-INF/skills"))
                .build();
    }


    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
        return QuestionAnswerAdvisor
                .builder(vectorStore)
                // the shelter is small, and small embedding models rank descriptions like
                // "looks like a gremlin" poorly (prancer came 16th of 18), so hand the model
                // every candidate and let it do the matching
                .searchRequest(SearchRequest.builder().topK(20).build())
                .promptTemplate(new PromptTemplate(
                        """
                                {query}
                                
                                Context information is below, surrounded by ---------------------
                                
                                if there's no information, then consider skills or information in the prompt to answer it.
                                
                                ---------------------
                                {question_answer_context}
                                ---------------------       
                                """
                ))
                .build();
    }
}

