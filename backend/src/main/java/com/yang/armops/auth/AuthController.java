package com.yang.armops.auth;

import com.yang.armops.audit.AuditService;
import com.yang.armops.users.UserDto;
import com.yang.armops.users.UserRepository;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Auth")
public class AuthController {
    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final AuditService auditService;

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {
    }

    public record LoginResponse(String token, UserDto user) {
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.email(), request.password()));
        } catch (BadCredentialsException ex) {
            auditService.recordAnonymous(request.email(), "LOGIN_FAILED", "user", null, null);
            throw ex;
        }
        var user = userRepository.findByEmail(request.email()).orElseThrow();
        auditService.recordFor(user.getId(), user.getEmail(), "LOGIN", "user", user.getId().toString(), null);
        return new LoginResponse(jwtService.generateAccessToken(user), UserDto.from(user));
    }

    @GetMapping("/me")
    public UserDto me() {
        var id = CurrentUser.id();
        return userRepository.findById(id).map(UserDto::from).orElseThrow();
    }
}
