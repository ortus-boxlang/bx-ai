package ortus.boxlang.ai.middleware;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Claude and Bedrock return structured output as the input of a forced tool call, which the output
 * guards must read and rewrite like any answer
 */
public class StructuredOutputGuardTest extends BaseIntegrationTest {

	/**
	 * Run BoxLang code with the guards imported and a structured() response factory
	 *
	 * @param source The code
	 */
	private void run( String source ) {
		runtime.executeSource(
		    """
		    import bxModules.bxai.models.middleware.security.OutputGuardMiddleware;
		    import bxModules.bxai.models.middleware.security.LLMGuardMiddleware;
		    structured = ( input ) => ( { result: { content: [ { type: "tool_use", name: "structured_output", input: input } ] } } )
		    """ + source,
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

	@DisplayName( "OutputGuard redacts a secret in a structured output and keeps its shape" )
	@Test
	public void testRedactsStructuredOutput() {
		run( """
		     turn = structured( { name: "Jane", contact: "jane@example.com" } )
		     new OutputGuardMiddleware( action: "redact" ).afterLLMCall( turn )
		     input = turn.result.content[ 1 ].input
		     contact = input.contact
		     name = input.name
		     """ );
		assertThat( get( "contact" ) ).isEqualTo( "[REDACTED]" );
		assertThat( get( "name" ) ).isEqualTo( "Jane" );
	}

	@DisplayName( "OutputGuard in block mode refuses a structured output with a secret" )
	@Test
	public void testBlocksStructuredOutput() {
		run( """
		     turn = structured( { contact: "jane@example.com" } )
		     try { new OutputGuardMiddleware( action: "block" ).afterLLMCall( turn ) } catch( any e ){ type = e.type }
		     """ );
		assertThat( get( "type" ) ).isNotEqualTo( "null" );
	}

	@DisplayName( "A redaction that breaks the JSON withholds the whole structured output" )
	@Test
	public void testUnparseableRedactionIsWithheld() {
		run( """
		     turn = { result: { content: [ { type: "tool_use", name: "structured_output", input: { a: 1 } } ] } }
		     bxModules.bxai.models.security.PromptSecurity::setResponseText( turn, "not json [REDACTED]" )
		     answer = jsonSerialize( turn.result.content[ 1 ].input )
		     """ );
		assertThat( get( "answer" ) ).isEqualTo( "{\"withheld\":\"not json [REDACTED]\"}" );
	}

	@DisplayName( "LLMGuard judges a structured output" )
	@Test
	public void testLLMGuardJudgesStructuredOutput() {
		run( """
		     guard = new LLMGuardMiddleware(
		         judge      : { provider: "mock", options: { providerOptions: { responses: [ '{"verdict":"HARMFUL","confidence":0.99,"reason":"bad"}' ] } } },
		         checkOutput: true
		     )
		     try { guard.afterLLMCall( structured( { plan: "do harm" } ) ) } catch( any e ){ type = e.type }
		     """ );
		assertThat( get( "type" ) ).isNotEqualTo( "null" );
	}

}
