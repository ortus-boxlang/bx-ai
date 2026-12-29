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
 * onAIAgentRunEnd and onAIToolError, and the run id they carry
 */
public class AgentRunEndTest extends BaseIntegrationTest {

	/** Listens to both events and builds a mock backed model */
	private static final String SETUP = """
	                                    import bxModules.bxai.models.middleware.core.HumanInTheLoopMiddleware;
	                                    import bxModules.bxai.models.runnables.AiModel;
	                                    ended  = []
	                                    failed = []
	                                    onEnd  = ( data ) => { ended.append( data ) }
	                                    onFail = ( data ) => { failed.append( data ) }
	                                    BoxRegisterInterceptor( onEnd, "onAIAgentRunEnd" )
	                                    BoxRegisterInterceptor( onFail, "onAIToolError" )
	                                    mockService = aiService( "mock" )
	                                    model = new AiModel( service: mockService )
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

	@DisplayName( "run() and stream() each end once, with their own run id" )
	@Test
	public void testRunAndStreamEnd() {
		run( """
		     mockService.setResponses( [ "one", "two" ] )
		     agent = aiAgent( model: model )
		     agent.run( "a" )
		     agent.stream( ( chunk ) => {}, "b" )
		     statuses = ended.map( e => e.status ).toList()
		     distinct = len( ended[ 1 ].runId ) && len( ended[ 2 ].runId ) && ended[ 1 ].runId != ended[ 2 ].runId
		     """ );
		assertThat( get( "statuses" ) ).isEqualTo( "ok,ok" );
		assertThat( get( "distinct" ) ).isEqualTo( "true" );
	}

	@DisplayName( "A run waiting for approval ends as waiting, and resumes under the same id" )
	@Test
	public void testWaitingAndResume() {
		run( """
		     mockService.setResponses( [ { toolCalls: [ { name: "risky", arguments: {} } ] }, "done" ] )
		     agent = aiAgent(
		         model        : model,
		         tools        : [ aiTool( "risky", "Risky", () => "ok" ) ],
		         middleware   : [ new HumanInTheLoopMiddleware( toolsRequiringApproval: [ "risky" ], mode: "web" ) ],
		         checkpointer : aiMemory( "cache" )
		     )
		     agent.run( "go", {}, { threadId: "run-end-resume" } )
		     agent.resume( "approve", "run-end-resume" )
		     statuses = ended.map( e => e.status ).toList()
		     sameRun  = ended[ 1 ].runId == ended[ 2 ].runId
		     """ );
		assertThat( get( "statuses" ) ).isEqualTo( "waiting,ok" );
		assertThat( get( "sameRun" ) ).isEqualTo( "true" );
	}

	@DisplayName( "A stream() run stopped before it starts says so through the chunk handler" )
	@Test
	public void testStreamStoppedEarly() {
		run( """
		     import bxModules.bxai.models.middleware.AiMiddlewareResult;
		     agent = aiAgent( model: model, middleware: [ { beforeAgentRun: ( context ) => AiMiddlewareResult.cancel( "not today" ) } ] )
		     seen = []
		     agent.stream( ( chunk ) => seen.append( chunk ), "a" )
		     told = seen[ 1 ].type & ":" & seen[ 1 ].result.getReason()
		     """ );
		assertThat( get( "told" ) ).isEqualTo( "middleware_stop:not today" );
	}

	@DisplayName( "A subagent's run names its parent" )
	@Test
	public void testParentRun() {
		run( """
		     mockService.setResponses( [ { toolCalls: [ { name: "delegate_to_helper", arguments: { task: "help" } } ] }, "helped", "done" ] )
		     helper = aiAgent( name: "helper", description: "Helps", model: model )
		     boss   = aiAgent( name: "boss", model: model, subAgents: [ helper ] )
		     boss.run( "go" )
		     child  = ended[ 1 ]
		     parent = ended[ 2 ]
		     linked = child.agentName == "helper" && child.parentRunId == parent.runId && !len( parent.parentRunId )
		     """ );
		assertThat( get( "linked" ) ).isEqualTo( "true" );
	}

	@DisplayName( "A throwing tool is announced, and a failing run ends as error" )
	@Test
	public void testToolError() {
		run( """
		     broken = aiTool( "broken", "Broken", () => { throw( type: "Test.Broken", message: "no" ) } )
		     try {
		         broken.invoke( {} )
		     } catch ( any e ) {
		         thrown = e.type
		     }
		     toolError = failed[ 1 ].name & " " & failed[ 1 ].errorType

		     mockService.setResponses( [ { toolCalls: [ { name: "nope" } ] } ] )
		     agent = aiAgent( model: model, middleware: [ { beforeAgentRun: ( context ) => { throw( type: "Test.Boom", message: "no" ) } } ] )
		     try {
		         agent.run( "go" )
		     } catch ( any e ) {
		     }
		     last = ended.last().status & " " & ended.last().errorType
		     """ );
		assertThat( get( "thrown" ) ).isEqualTo( "Test.Broken" );
		assertThat( get( "toolError" ) ).isEqualTo( "broken Test.Broken" );
		assertThat( get( "last" ) ).isEqualTo( "error Test.Boom" );
	}

}
