/**
 * [BoxLang]
 *
 * Copyright [2023] [Ortus Solutions, Corp]
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS"
 * BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package ortus.boxlang.ai.middleware;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * options.delegateTo: a sub-agent answers the whole run
 */
public class AgentDelegateToTest extends BaseIntegrationTest {

	/** A parent and a sub-agent, each on a mock of its own, and the parent's memory */
	private static final String SETUP = """
	                                    import bxModules.bxai.models.runnables.AiModel;
	                                    seen     = []
	                                    listen   = data => { if ( data.agent.getAgentName() == "billing" ) { seen.append( data.messages.map( m => m.content ) ) } }
	                                    BoxRegisterInterceptor( listen, "beforeAIAgentRun" )
	                                    billing  = aiAgent( name: "billing", description: "Invoices", model: new AiModel( service: aiService( "mock" ).setResponses( [ "from billing", "again" ] ) ) )
	                                    memory   = aiMemory( "window" )
	                                    main     = aiAgent( name: "main", model: new AiModel( service: aiService( "mock" ).setResponses( [ "from main" ] ) ), memory: memory, subAgents: [ billing ] )
	                                    """;

	/**
	 * @param code The test's code, run after the setup
	 */
	private void run( String code ) {
		runtime.executeSource( SETUP + code, context );
	}

	/**
	 * @param name A variable set by the code
	 *
	 * @return Its value as text
	 */
	private String get( String name ) {
		return String.valueOf( variables.get( Key.of( name ) ) );
	}

	@DisplayName( "run() answers with the sub-agent, which reads the history, and the parent keeps the turn" )
	@Test
	void runDelegates() {
		run( """
		     first  = main.run( "hello" )
		     second = main.run( "my invoice", {}, { delegateTo: "billing" } )
		     kept   = memory.getAll().map( m => m.content ).toList( "|" )
		     read   = seen.last().toList( "|" )
		     """ );
		assertThat( get( "second" ) ).isEqualTo( "from billing" );
		assertThat( get( "kept" ) ).contains( "hello|from main|my invoice|from billing" );
		assertThat( get( "read" ) ).contains( "hello|from main|my invoice" );
	}

	@DisplayName( "stream() streams the sub-agent's answer" )
	@Test
	void streamDelegates() {
		run( """
		     said = ""
		     main.stream( chunk => { said &= chunk.choices?.first()?.delta?.content ?: "" }, "my invoice", {}, { delegateTo: "billing" } )
		     kept = memory.getAll().map( m => m.content ).toList( "|" )
		     """ );
		assertThat( get( "said" ) ).isEqualTo( "from billing" );
		assertThat( get( "kept" ) ).contains( "my invoice|from billing" );
	}

	@DisplayName( "A name that is no sub-agent is refused" )
	@Test
	void unknownIsRefused() {
		run( """
		     try {
		         main.run( "hi", {}, { delegateTo: "nobody" } )
		         refused = "no"
		     } catch ( InvalidArgument e ) {
		         refused = e.message
		     }
		     """ );
		assertThat( get( "refused" ) ).contains( "nobody" );
	}
}
