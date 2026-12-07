package knowledge.articles_test

import rego.v1

import data.knowledge.articles

test_bot_sees_public_only if articles.audiences == {"public"} with input as {"client_id": "voicebot", "roles": ["knowledge-read"]}

test_assignee_sees_both if articles.audiences == {"public", "internal"} with input as {"client_id": "mcp-server", "roles": ["knowledge-read-internal"]}

test_internal_role_includes_public if "public" in articles.audiences with input as {"roles": ["knowledge-read-internal"]}

test_both_roles_see_both if articles.audiences == {"public", "internal"} with input as {"roles": ["knowledge-read", "knowledge-read-internal"]}

test_no_role_sees_nothing if count(articles.audiences) == 0 with input as {"client_id": "x", "roles": []}

test_unrelated_roles_see_nothing if count(articles.audiences) == 0 with input as {"roles": ["ticketing-read-all", "ticketing-act-on-behalf"]}

test_allow_with_role if articles.allow with input as {"roles": ["knowledge-read"]}

test_no_allow_without_role if not articles.allow with input as {"roles": []}

test_missing_roles_sees_nothing if not articles.allow with input as {}
