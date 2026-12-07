package dev.fridman.siteaccess.security;

import dev.fridman.siteaccess.config.JwtProperties;
import dev.fridman.siteaccess.domain.UserAccount;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class JwtService {

    private final JwtEncoder jwtEncoder;
    private final JwtProperties properties;
    private final Clock clock;

    public String issue(UserAccount user) {
        Instant now = clock.instant();
        Instant expires = now.plus(Duration.ofMinutes(properties.ttlMinutes()));
        String issuer = properties.issuer() == null || properties.issuer().isBlank()
                ? "site-access-manager"
                : properties.issuer();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .issuedAt(now)
                .expiresAt(expires)
                .subject(user.getUsername())
                .claim("role", user.getRole().name())
                .claim("uid", user.getId())
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public long ttlSeconds() {
        return Duration.ofMinutes(properties.ttlMinutes()).toSeconds();
    }
}
