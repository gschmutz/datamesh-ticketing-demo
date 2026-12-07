"""Who is calling and what they may see: token check (ADR 0009) and the Access Policy in OPA (ADR 0014)."""
from dataclasses import dataclass

import httpx
import jwt

from . import config


class Unauthorized(Exception):
    pass


class Forbidden(Exception):
    pass


class PolicyUnavailable(Exception):
    pass


@dataclass(frozen=True)
class Caller:
    client_id: str
    roles: tuple


class TokenChecker:
    """Checks signature, issuer, expiry and the audience of an OAuth2 access token issued by Keycloak."""

    def __init__(self, issuer=None, audience=None):
        self.issuer = issuer or config.AUTH_ISSUER_URI
        self.audience = audience or config.AUTH_AUDIENCE
        self._jwks = jwt.PyJWKClient(f"{self.issuer}/protocol/openid-connect/certs", cache_keys=True)

    def caller(self, authorization):
        if not authorization or not authorization.lower().startswith("bearer "):
            raise Unauthorized("missing bearer token")
        token = authorization[7:].strip()
        try:
            key = self._jwks.get_signing_key_from_jwt(token).key
            claims = jwt.decode(token, key, algorithms=["RS256"], issuer=self.issuer, audience=self.audience,
                                options={"require": ["exp", "iss"]})
        except (jwt.PyJWTError, jwt.PyJWKClientError) as e:
            raise Unauthorized(str(e)) from e
        roles = (claims.get("realm_access") or {}).get("roles") or []
        return Caller(str(claims.get("azp", "")), tuple(roles))


class Policy:
    """The audiences a caller may see, decided by policy/knowledge-access.rego; no answer means no articles."""

    def __init__(self, url=None):
        self._client = httpx.Client(base_url=(url or config.OPA_URL).rstrip("/"), timeout=3)

    def audiences(self, caller: Caller):
        try:
            r = self._client.post("/v1/data/knowledge/articles/audiences",
                                  json={"input": {"client_id": caller.client_id, "roles": list(caller.roles)}})
            r.raise_for_status()
            result = r.json().get("result")
        except (httpx.HTTPError, ValueError) as e:
            raise PolicyUnavailable(str(e)) from e
        if not isinstance(result, list):
            raise PolicyUnavailable("unexpected answer from OPA")
        if not result:
            raise Forbidden("this caller may not read knowledge articles")
        return [a.upper() for a in result]
