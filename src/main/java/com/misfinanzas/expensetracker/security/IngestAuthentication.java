package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.IngestIdentity;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

/** An ingest request that presented a valid token: the caller is the {@link IngestIdentity} behind it. */
public final class IngestAuthentication extends AbstractAuthenticationToken {

    private final IngestIdentity identity;

    public IngestAuthentication(IngestIdentity identity) {
        super(AuthorityUtils.createAuthorityList("ROLE_INGEST"));
        this.identity = identity;
        setAuthenticated(true);
    }

    public IngestIdentity identity() {
        return identity;
    }

    @Override
    public Object getPrincipal() {
        return identity;
    }

    @Override
    public Object getCredentials() {
        return ""; // the secret is never kept
    }

    @Override
    public String getName() {
        return "ingest-token:" + identity.tokenId();
    }
}
