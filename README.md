# Bootiful Spring AI: Pooch Palace

This project demonstrates the use of Spring AI Agent with logging capabilities.

## Running the Application

1. First, ensure you have:
   - Java 25
   - Docker installed
   - Ollama installed

2. Pull required models:
```shell
ollama pull gemma4:31b
ollama pull embeddinggemma
```

3. Start PostgreSQL with pgvector:
```shell
docker run -d --name pgvector -p 5432:5432 \
  -e POSTGRES_DB=mydatabase -e POSTGRES_USER=myuser -e POSTGRES_PASSWORD=secret \
  pgvector/pgvector:pg16
```

4. Create the dogs table:
```sql
create table if not exists dog (
    id serial primary key,
    name text not null,
    description text not null,
    owner text
);

insert into dog (id, name, description) values
    (1, 'Bella', 'A golden Poodle known for being calm.'),
    (45, 'Prancer', 'A demonic, neurotic, man hating, animal hating, children hating dogs that look like gremlins.'),
    (97, 'Rocky', 'A brown Chihuahua known for being protective.');
```

5. Run the scheduler application:
```shell
cd scheduler && ./mvnw spring-boot:run
```

6. In another terminal, run the assistant application:
```shell
cd assistant && ./mvnw spring-boot:run
```

7. Test with the script:
```shell
./script.sh
```

## Logging Configuration

The project already includes comprehensive logging configuration in `application.properties`:
- `logging.level.org.springframework.ai.agent=debug` enables detailed agent execution logging
- This provides visibility into all agent operations without requiring custom listener implementations

The script.sh will now show detailed logs when executed.

## a2a service setup 
* add: 
   ```
        <dependency>
            <groupId>org.springframework.experimental.ai</groupId>
            <artifactId>spring-ai-agent-a2a-server</artifactId>
            <version>0.8.0</version>
        </dependency>
        <dependency>
            <groupId>org.springaicommunity</groupId>
            <artifactId>spring-ai-a2a-server-autoconfigure</artifactId>
            <version>0.4.0</version>
        </dependency>
   ```
* then build an agent by wrapping and adapting the agent we just build:
```
	@Bean
	Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
		GraphAgent<String, ScheduledAdoption> delegate = GraphAgent
				.builder(adoptionGraph)//
				.name("adoption-agent")//
				.build();
		return ConvertingAgent
				.builder(delegate)//
				.name("adoption-agent")//
				.description("adopts dogs from Pooch Palace: intake, screening, human approval and scheduling")//
				.enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoints"))))//
				.build();
	}

	@Bean
	AgentExecutor a2aAgentExecutor(Agent<List<Part<?>>, List<Artifact>> a2aAdoptionAgent) {
		return new AgentExecutorAdapter(a2aAdoptionAgent);
	}

	@Bean
	AgentCard a2aAgentCard() {
		String url = "http://localhost:" + this.port + "/";
		return AgentCard
				.builder()//
				.name("Pooch Palace Adoption Agent")//
				.description("take an adoption application, screen it, get it approved, and schedule a pickup")//
				.provider(new AgentProvider("Pooch Palace", "https://pooch.palace"))//
				.version("0.8.0")//
				.capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())//
				.defaultInputModes(List.of("text/plain"))//
				.defaultOutputModes(List.of("application/json"))//
				.skills(List.of(AgentSkill
						.builder()//
						.id("adopt")//
						.name("adopt a dog")//
						.description("submit an adoption application and get it scheduled")//
						.tags(List.of("dog", "adoption"))//
						.build()))//
				.url(url)//
				.supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))//
				.build();
	}

```
* make sure u have `a2a` installed: 
```shell
brew tap a2aproject/a2a-cli https://github.com/a2aproject/a2a-cli
brew install a2a
```
* `a2a card get http://localhost:8080/.well-known/agent-card.json`
