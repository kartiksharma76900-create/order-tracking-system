package com.kartik.ordertracking.service;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;

@Configuration
class AccessConfig {
    @Bean
    SecretKeySpec signingKey(@Value("${JWT_SECRET:}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) bytes = new SecureRandom().generateSeed(32);
        if (bytes.length < 32) throw new IllegalStateException("JWT_SECRET needs 32 bytes");
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtDecoder decoder(SecretKeySpec key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("parcel"));
        return decoder;
    }

    @Bean
    JwtEncoder encoder(SecretKeySpec key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        // Only explicit Authorization headers authenticate requests. No cookie sessions.
        return http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                    .requestMatchers("/", "/index.html", "/favicon.ico", "/error",
                            "/api/auth/signup", "/api/auth/login").permitAll()
                    .requestMatchers("/api/orders", "/api/orders/**").authenticated()
                    .anyRequest().hasAuthority("SCOPE_admin"))
                .oauth2ResourceServer(o -> o.jwt(j -> {})).build();
    }
}

@Entity
@Table(name="parcel_accounts")
class Account {
    @Id String username;
    @Column(nullable=false) String passwordHash;
    @Version Long revision;
    protected Account() {}
    Account(String username, String hash) {
        this.username = username;
        this.passwordHash = hash;
    }
}

interface Accounts extends JpaRepository<Account,String> {}

@RestController
@RequestMapping("/api/auth")
public class AccessController {
    public record Login(@NotBlank @Pattern(regexp="[a-zA-Z0-9_.-]{3,32}") String username,
                        @NotBlank @Size(min=10,max=72) String password) {}

    private final Accounts accounts;
    private final JwtEncoder encoder;
    private final String adminPassword;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(11);
    private final String dummy = bcrypt.encode("not-a-user");
    private final Semaphore slots = new Semaphore(3);
    private int attempts;
    private long reset;

    AccessController(Accounts accounts, JwtEncoder encoder,
                     @Value("${ADMIN_PASSWORD:}") String adminPassword) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.adminPassword = adminPassword;
    }

    @PostMapping("/signup")
    public Map<String,String> signup(@Valid @RequestBody Login input) {
        return authenticate(input,true);
    }

    @PostMapping("/login")
    public Map<String,String> login(@Valid @RequestBody Login input) {
        return authenticate(input,false);
    }

    private synchronized boolean capacity() {
        long now = System.currentTimeMillis();
        if(now >= reset) { reset = now + 60000; attempts = 0; }
        return ++attempts <= 60 && slots.tryAcquire();
    }

    private Map<String,String> authenticate(Login input, boolean create) {
        if (!capacity()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            String name = input.username().toLowerCase(Locale.ROOT);
            byte[] pass = input.password().getBytes(StandardCharsets.UTF_8);
            if(pass.length > 72 || input.password().contains("\0"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            boolean admin = name.equals("admin");
            if (create) {
                if (admin || accounts.existsById(name)) throw new ResponseStatusException(HttpStatus.CONFLICT);
                try {
                    accounts.saveAndFlush(new Account(name,bcrypt.encode(input.password())));
                } catch (DataIntegrityViolationException ex) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT);
                }
            } else if (admin) {
                if (adminPassword.length() < 16 ||
                        !MessageDigest.isEqual(adminPassword.getBytes(StandardCharsets.UTF_8), pass))
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            } else {
                var account = accounts.findById(name);
                if (!bcrypt.matches(input.password(),account.map(a -> a.passwordHash).orElse(dummy)) || account.isEmpty())
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            var now = Instant.now();
            String role = admin ? "admin" : "customer";
            var claims = JwtClaimsSet.builder().issuer("parcel").subject(name)
                    .issuedAt(now).expiresAt(now.plusSeconds(1800)).claim("scope",role).build();
            var header = JwsHeader.with(MacAlgorithm.HS256).build();
            return Map.of("token", encoder.encode(JwtEncoderParameters.from(header,claims)).getTokenValue(),
                    "role",role,"username",name);
        } finally {
            slots.release();
        }
    }
}
