package app.livelight.account;

import java.util.Locale;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import app.livelight.admin.PlatformSettings;
import app.livelight.session.AttemptLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/account")
class AccountController {

    private static final String EMAIL = "\\s*[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+\\.[^@\\s\\p{Cntrl}]+\\s*";

    /** `code` is an invitation, or the setup code for the first administrator. */
    record RegisterRequest(@NotNull @Size(max = 254) @Pattern(regexp = EMAIL, message = "is not an email address") String email,
                           @NotBlank @Size(max = 60) @Pattern(regexp = "\\P{Cntrl}*") String name,
                           @NotNull @Size(max = 200) String password, @Size(max = 200) String code) {
    }

    record SignInRequest(@NotNull @Size(max = 254) String email, @NotNull @Size(max = 200) String password) {
    }

    record PasswordRequest(@NotNull @Size(max = 200) String password) {
    }

    record ChangeRequest(@NotNull @Size(max = 200) String current, @NotNull @Size(max = 200) String password) {
    }

    record ResetRequest(@NotNull @Size(max = 200) String code, @NotNull @Size(max = 200) String password) {
    }

    record Me(String email, String name, boolean admin) {
    }

    /** `me` is null when signed out. The rest tells the pages what to offer. */
    record State(Me me, String registration, boolean guestRooms, boolean maintenance, int maxCapacity, int guestRetentionDays, int ownerRetentionDays) {
    }

    private final AccountService accounts;
    private final PlatformSettings platform;
    private final AttemptLimiter limiter;

    AccountController(AccountService accounts, PlatformSettings platform, AttemptLimiter limiter) {
        this.accounts = accounts;
        this.platform = platform;
        this.limiter = limiter;
    }

    @GetMapping
    State state(HttpServletRequest request) {
        limiter.begin("page load", limiter.address(request), 2_000);
        var p = platform.get();
        Me me = accounts.find(request).map(s -> new Me(s.email(), s.name(), s.admin())).orElse(null);
        return new State(me, p.registration(), p.guestRooms(), p.maintenance(), p.maxCapacity(), p.guestRetentionDays(), p.ownerRetentionDays());
    }

    @PostMapping
    ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request) {
        limiter.begin("register", limiter.address(request), 20);
        return with(accounts.register(body.email(), body.name(), body.password(), body.code()));
    }

    @PostMapping("/admin-setup")
    ResponseEntity<Void> setUpAdmin(@Valid @RequestBody RegisterRequest body, HttpServletRequest request) {
        // By address, so strangers cannot keep the owner out. The code is far too long to guess.
        limiter.begin("administrator setup", limiter.address(request), 20);
        return with(accounts.setUpAdmin(body.code() == null ? "" : body.code(), body.email(), body.name(), body.password()));
    }

    @PostMapping("/sign-in")
    ResponseEntity<Void> signIn(@Valid @RequestBody SignInRequest body, HttpServletRequest request) {
        return guess(request, body.email(), () -> accounts.signIn(body.email(), body.password(), accounts.find(request)));
    }

    @PostMapping("/sign-out")
    ResponseEntity<Void> signOut(HttpServletRequest request) {
        Optional<AccountSession> session = accounts.find(request);
        return session.isEmpty() ? ResponseEntity.noContent().build() : with(accounts.signOut(session.get()));
    }

    @PostMapping("/admin-session")
    ResponseEntity<Void> confirmAdmin(@Valid @RequestBody PasswordRequest body, HttpServletRequest request) {
        AccountSession session = accounts.require(request);
        return confirm(session, () -> accounts.confirmAdmin(session, body.password()));
    }

    @PostMapping("/password")
    ResponseEntity<Void> changePassword(@Valid @RequestBody ChangeRequest body, HttpServletRequest request) {
        AccountSession session = accounts.require(request);
        return confirm(session, () -> accounts.changePassword(session, body.current(), body.password()));
    }

    @PostMapping("/password-reset")
    ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetRequest body, HttpServletRequest request) {
        limiter.begin("password reset", limiter.address(request), 20);
        return with(accounts.resetPassword(body.code(), body.password()));
    }

    @PostMapping("/deletion")
    ResponseEntity<Void> delete(@Valid @RequestBody PasswordRequest body, HttpServletRequest request) {
        AccountSession session = accounts.require(request);
        return confirm(session, () -> accounts.delete(session, body.password()));
    }

    private interface PasswordCheck {
        ResponseCookie run();
    }

    /**
     * Limits wrong passwords three ways: one person trying one account, many people
     * trying one account, and one person trying many accounts. Right ones do not count.
     */
    private ResponseEntity<Void> guess(HttpServletRequest request, String typedEmail, PasswordCheck check) {
        String email = typedEmail.strip().toLowerCase(Locale.ROOT);
        String address = limiter.address(request);
        var tries = new AttemptLimiter.Try[] {
                // First, so that one address cannot fill the table with made-up emails.
                limiter.begin("sign in from one address", address, 60),
                limiter.begin("sign in", address + " " + email, 10),
                limiter.begin("sign in to one account", email, 100)};
        ResponseCookie cookie = check.run();
        for (var t : tries) t.succeeded();
        return with(cookie);
    }

    /** Someone already signed in has their own count, so strangers guessing at the account cannot lock them out of it. */
    private ResponseEntity<Void> confirm(AccountSession session, PasswordCheck check) {
        var attempt = limiter.begin("confirm password", session.accountId().toString(), 10);
        ResponseCookie cookie = check.run();
        attempt.succeeded();
        return with(cookie);
    }

    private static ResponseEntity<Void> with(ResponseCookie cookie) {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build();
    }
}
