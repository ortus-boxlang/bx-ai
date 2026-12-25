package ortus.boxlang.ai.middleware;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * One agent serves many runs at once, so the tool call limit is counted per run. The overlap is made
 * deterministic by a tool that runs the same agent again while the first run is still going.
 */
public class MaxToolCallsPerRunTest extends BaseIntegrationTest {

	/**
	 * Run an agent whose "nested" tool starts a second run of itself
	 *
	 * @param maxCalls The limit of each run
	 * @param script   The model's turns, shared by both runs, in the order they are asked
	 */
	private void run( int maxCalls, String script ) {
		runtime.executeSource(
		    """
		    import bxModules.bxai.models.middleware.core.MaxToolCallsMiddleware;
		    import bxModules.bxai.models.runnables.AiModel;
		    pinged = []
		    holder = {}
		    ping   = aiTool( "ping", "Ping", () => { pinged.append( 1 ); return "pong" } )
		    nested = aiTool( "nested", "Start another run", () => { holder.agent.run( "inner" ); return "done" } )
		    mockService = aiService( "mock" )
		    mockService.setResponses( %s )
		    holder.agent = aiAgent( model: new AiModel( service: mockService ), tools: [ ping, nested ], middleware: [ new MaxToolCallsMiddleware( maxCalls: %d ) ] )
		    result = holder.agent.run( "outer" )
		    cancelled = !isSimpleValue( result ) && result.isCancelled()
		    pings = pinged.len()
		    """.formatted(
		        script, maxCalls ),
		    context
		);
	}

	/**
	 * @param name A variable set by the code
	 *
	 * @return Its value as text
	 */
	private String get( String name ) {
		return String.valueOf( variables.get( Key.of( name ) ) );
	}

	/**
	 * A run started mid-way must not give the first run its calls back
	 */
	@DisplayName( "Another run does not reset this run's count" )
	@Test
	public void testOtherRunDoesNotReset() {
		run( 3, """
		        [
		            { toolCalls: [ { name: "ping" } ] },
		            { toolCalls: [ { name: "ping" } ] },
		            { toolCalls: [ { name: "nested" } ] },
		            "inner done",
		            { toolCalls: [ { name: "ping" } ] },
		            "outer done"
		        ]
		        """ );
		assertThat( get( "cancelled" ) ).isEqualTo( "true" );
		assertThat( get( "pings" ) ).isEqualTo( "2" );
	}

	/**
	 * A run started mid-way must not use up the first run's limit
	 */
	@DisplayName( "Another run's calls are not charged to this run" )
	@Test
	public void testOtherRunIsNotCharged() {
		run( 2, """
		        [
		            { toolCalls: [ { name: "nested" } ] },
		            { toolCalls: [ { name: "ping" } ] },
		            { toolCalls: [ { name: "ping" } ] },
		            "inner done",
		            { toolCalls: [ { name: "ping" } ] },
		            "outer done"
		        ]
		        """ );
		assertThat( get( "cancelled" ) ).isEqualTo( "false" );
		assertThat( get( "pings" ) ).isEqualTo( "3" );
	}

}
