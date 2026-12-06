package io.github.gschmutz.datamesh.ticketing.api;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import org.springframework.graphql.execution.DataFetcherExceptionResolverAdapter;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.stereotype.Component;

/** Access policy failures as GraphQL errors, with the same meaning as the 403 and 503 of the REST API. */
@Component
class GraphQlErrors extends DataFetcherExceptionResolverAdapter {
    @Override
    protected GraphQLError resolveToSingleError(Throwable e, DataFetchingEnvironment env) {
        if (e instanceof AccessPolicy.SubjectRefusedException) {
            return GraphqlErrorBuilder.newError(env).errorType(ErrorType.FORBIDDEN).message(e.getMessage()).build();
        }
        if (e instanceof AccessPolicy.PolicyUnavailableException) {
            return GraphqlErrorBuilder.newError(env).errorType(ErrorType.INTERNAL_ERROR)
                    .message("The access policy cannot be evaluated, no tickets are returned").build();
        }
        return null;
    }
}
