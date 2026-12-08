package io.github.gschmutz.datamesh.devices.api;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import org.springframework.graphql.execution.DataFetcherExceptionResolverAdapter;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.stereotype.Component;

/** Access policy failures as GraphQL errors. */
@Component
class GraphQlErrors extends DataFetcherExceptionResolverAdapter {
    @Override
    protected GraphQLError resolveToSingleError(Throwable e, DataFetchingEnvironment env) {
        if (e instanceof AccessPolicy.SubjectRefusedException || e instanceof AccessPolicy.ForbiddenException) {
            return GraphqlErrorBuilder.newError(env).errorType(ErrorType.FORBIDDEN).message(e.getMessage()).build();
        }
        if (e instanceof AccessPolicy.PolicyUnavailableException) {
            return GraphqlErrorBuilder.newError(env).errorType(ErrorType.INTERNAL_ERROR)
                    .message("The access policy cannot be evaluated, no print jobs are returned").build();
        }
        return null;
    }
}
