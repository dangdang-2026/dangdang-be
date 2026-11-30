package com.dangdang.domain.auth.controller;

import com.dangdang.domain.auth.dto.request.LoginRequest;
import com.dangdang.domain.auth.dto.response.EmailCodeSendResponse;
import com.dangdang.domain.auth.dto.response.TokenResponse;
import com.dangdang.domain.auth.service.*;
import com.dangdang.global.security.jwt.JwtCookieWriter;
import com.dangdang.global.security.jwt.JwtProvider;
import com.dangdang.global.security.jwt.TokenType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import com.dangdang.domain.auth.dto.request.EmailCodeRequest;
import com.dangdang.domain.auth.dto.request.EmailVerifyRequest;
import com.dangdang.domain.auth.dto.request.SignupRequest;
import com.dangdang.domain.auth.dto.response.SignupResponse;
import com.dangdang.domain.auth.dto.request.EmailAvailabilityRequest;
import com.dangdang.domain.auth.dto.response.EmailAvailabilityResponse;
import com.dangdang.domain.auth.dto.request.KakaoLoginRequest;
import com.dangdang.domain.auth.dto.request.KakaoSignupRequest;
import com.dangdang.domain.auth.dto.response.KakaoLoginResponse;
import com.dangdang.domain.auth.dto.request.PasswordResetConfirmRequest;
import com.dangdang.domain.auth.dto.request.PasswordResetMailRequest;
import com.dangdang.domain.auth.dto.response.PasswordResetVerifyResponse;
import com.dangdang.domain.auth.service.PasswordResetService;
import com.dangdang.global.common.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name="Auth", description = "회원가입·로그인 API")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final EmailVerificationService emailVerificationService;
    private final SignupService signupService;
    private final LoginService loginService;
    private final KakaoLoginService kakaoLoginService;
    private final PasswordResetService passwordResetService;
    private final TokenService tokenService;
    private final JwtProvider jwtProvider;
    private final JwtCookieWriter jwtCookieWriter;

    @Operation(
            summary = "[ 사용자 | 토큰 X | 이메일 중복 확인 ]",
            description =
                    """
                    **Parameters** email: 가입하려는 이메일
                    **Returns** available(쓸 수 있으면 true), authProvider(이미 가입이면 EMAIL 또는 KAKAO, 아니면 null)
                    """)
    @PostMapping("/email/availability")
    public ResponseEntity<BaseResponse<EmailAvailabilityResponse>> checkEmail(
            @Valid @RequestBody EmailAvailabilityRequest request) {
        EmailAvailabilityResponse response = signupService.checkEmail(request.email());
        return ResponseEntity.ok(BaseResponse.success(200, "이메일 확인에 성공했습니다.", response));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 인증번호 받기 ]",
            description =
                    """
                    **Parameters** email: 인증번호를 받을 이메일
                    **Returns** remainingSends(오늘 더 받을 수 있는 횟수), expiresInSeconds(600), resendAfterSeconds(60).
                    이미 가입된 이메일 AUTH_40901, 60초 안에 다시 AUTH_42904 + data.retryAfterSeconds(하루 횟수엔 안 셈),
                    하루 5번 넘으면 AUTH_42901, 메일 발송 실패 AUTH_50202(오늘 횟수는 하루 2번까지 돌려줌, 60초 대기는 그대로)
                    """)
    @PostMapping("/email/code")
    public ResponseEntity<BaseResponse<EmailCodeSendResponse>> sendCode(
            @Valid @RequestBody EmailCodeRequest request) {
        return ResponseEntity.ok(BaseResponse.success(200, "인증번호 발송에 성공했습니다.",
                emailVerificationService.sendCode(request.email())));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 인증번호 확인 ]",
            description =
                    """
                    **Parameters** email, code(6자리)
                    **Returns** 성공 시 data 없음 (같은 번호로 다시 불러도 200, 다른 번호면 AUTH_40001).
                    틀리면 AUTH_40002 + data.remainingAttempts, 5번 틀리면 AUTH_40010, 10분 지나면 AUTH_40001
                    """)
    @PostMapping("/email/verify")
    public ResponseEntity<BaseResponse<Void>> verify(
            @Valid @RequestBody EmailVerifyRequest request) {
        emailVerificationService.verify(request.email(), request.code());
        return ResponseEntity.ok(BaseResponse.success(200, "이메일 인증에 성공했습니다.", null));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 회원가입 ]",
            description =
                    """
                    **Parameters** email(인증 완료), displayName(부를 이름), password
                    **Returns** userId. 인증 안 했으면 AUTH_40003, 이미 가입이면 AUTH_40901
                    """)
    @PostMapping("/signup")
    public ResponseEntity<BaseResponse<SignupResponse>> signup(
            @Valid @RequestBody SignupRequest request) {
        SignupResponse response = new SignupResponse(signupService.signup(request));
        return ResponseEntity.status(201)
                .body(BaseResponse.success(201, "회원가입에 성공했습니다.", response));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 로그인 ]",
            description =
                    """
                    **Parameters** email, password
                    **Returns (쿠키)** ACCESS_TOKEN, REFRESH_TOKEN.
                    틀리면 AUTH_40004 + data.remainingAttempts, 잠기면 AUTH_42902 + data.retryAfterSeconds.
                    없는 이메일·카카오 계정도 AUTH_40004 (같은 문구·같은 횟수 — 가입 여부를 알려 주지 않음)
                    """)
    @PostMapping("/login")
    public ResponseEntity<BaseResponse<Void>> login(@Valid @RequestBody LoginRequest request) {
        TokenResponse tokens = loginService.login(request);
        return ResponseEntity.ok()
                .headers(tokenCookies(tokens))
                .body(BaseResponse.success(200, "로그인에 성공했습니다.", null));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 카카오 로그인 ]",
            description =
                    """
                    **Parameters** code(카카오가 준 인가 코드), redirectUri(코드를 받을 때 쓴 주소)
                    **Returns** result
                    - LOGGED_IN: 쿠키 ACCESS_TOKEN·REFRESH_TOKEN (카카오로 가입했거나 카카오를 연결한 계정)
                    - NEEDS_SIGNUP: 계정을 아직 안 만듦 + kakaoToken(10분) → K-08
                    - EMAIL_ACCOUNT_EXISTS: 같은 이메일 계정 있음 + kakaoToken · email · maskedEmail → K-07
                    코드가 틀렸거나 이미 썼으면 AUTH_40006, 허용 안 된 주소면 AUTH_40007, 카카오 장애면 AUTH_50201
                    """)
    @PostMapping("/kakao")
    public ResponseEntity<BaseResponse<KakaoLoginResponse>> kakaoLogin(
            @Valid @RequestBody KakaoLoginRequest request) {
        KakaoLoginService.Result result = kakaoLoginService.login(request.code(), request.redirectUri());
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (result.tokens() != null) {
            ok.headers(tokenCookies(result.tokens()));
        }
        return ok.body(BaseResponse.success(200, "카카오 확인에 성공했습니다.", KakaoLoginResponse.from(result)));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 카카오로 가입 (K-08) ]",
            description =
                    """
                    **Parameters** kakaoToken(카카오 로그인 응답, 한 번만)
                    **Returns (쿠키)** 201 + ACCESS_TOKEN·REFRESH_TOKEN → 동의 화면 A-01로.
                    토큰이 없거나 10분 지났거나 이미 썼으면 AUTH_40011, 카카오에 인증된 이메일이 없으면 AUTH_40012,
                    같은 이메일 계정이 있으면 AUTH_40902, 이 카카오가 이미 다른 계정에 붙었으면 AUTH_40903.
                    가입에 성공할 때만 토큰을 쓴다 — 400·409로 막히면 같은 토큰으로 이메일 로그인 뒤 /api/me/kakao 연결 가능
                    """)
    @PostMapping("/kakao/signup")
    public ResponseEntity<BaseResponse<Void>> kakaoSignup(@Valid @RequestBody KakaoSignupRequest request) {
        TokenResponse tokens = kakaoLoginService.signup(request.kakaoToken());
        return ResponseEntity.status(201)
                .headers(tokenCookies(tokens))
                .body(BaseResponse.success(201, "카카오로 가입했습니다.", null));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 비밀번호 찾기 (링크 보내기) ]",
            description =
                    """
                    **Parameters** email
                    **Returns** 가입 여부와 관계없이 항상 200 (계정이 있는지 알려 주지 않음). 링크는 30분, 한 번만.
                    같은 이메일로 하루 5번 넘으면 AUTH_42903
                    60초 안에 다시 보내면 AUTH_42904 + data.retryAfterSeconds (없는 이메일도 같음, 하루 횟수엔 안 셈). 메일은 따로 보내서 실패해도 200 (계정이 있는지 드러나지 않게)
                    """)
    @PostMapping("/password/reset/request")
    public ResponseEntity<BaseResponse<Void>> sendResetLink(
            @Valid @RequestBody PasswordResetMailRequest request) {
        passwordResetService.sendLink(request.email());
        return ResponseEntity.ok(BaseResponse.success(200, "가입된 이메일이면 재설정 링크를 보냈어요.", null));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 비밀번호 재설정 링크 확인 ]",
            description =
                    """
                    **Parameters** token(메일 링크의 ?token= 값)
                    **Returns** 쓸 수 있으면 valid(true) · email(가린 형태, ji***@x.com) · expiresAt(보낸 뒤 30분)
                    이미 비밀번호를 바꾼 링크면 AUTH_40013, 30분 지남·새 링크를 받아 무효·없는 토큰이면 AUTH_40008
                    확인만 하고 링크는 쓰지 않아서 그대로 /password/reset/confirm 에 보내면 된다
                    """)
    @GetMapping("/password/reset/verify")
    public ResponseEntity<BaseResponse<PasswordResetVerifyResponse>> verifyResetLink(@RequestParam String token) {
        return ResponseEntity.ok(BaseResponse.success(200, "쓸 수 있는 링크예요.", passwordResetService.verify(token)));
    }

    @Operation(
            summary = "[ 사용자 | 토큰 X | 비밀번호 재설정 ]",
            description =
                    """
                    **Parameters** token(메일 링크의 ?token= 값), newPassword
                    **Returns** 성공 시 data 없음 + 모든 기기 로그아웃. 링크 만료·이미 씀이면 AUTH_40008, 이전과 같으면 AUTH_40009
                    """)
    @PostMapping("/password/reset/confirm")
    public ResponseEntity<BaseResponse<Void>> resetPassword(
            @Valid @RequestBody PasswordResetConfirmRequest request) {
        passwordResetService.confirm(request.token(), request.newPassword());
        return ResponseEntity.ok(BaseResponse.success(200, "비밀번호 재설정에 성공했습니다.", null));
    }

    @Operation(
            summary = "[ 사용자 | Refresh 쿠키 | 토큰 재발급 ]",
            description =
                    """
                    **Parameters** 없음 (REFRESH_TOKEN 쿠키를 읽음)
                    **Returns (쿠키)** 새 ACCESS_TOKEN, 새 REFRESH_TOKEN. 이미 쓴·만료·로그아웃한 Refresh 면 AUTH_40103
                    """)
    @PostMapping("/refresh")
    public ResponseEntity<BaseResponse<Void>> refresh(HttpServletRequest request) {
        TokenResponse tokens = tokenService.reissue(jwtProvider.resolveRefreshToken(request));
        return ResponseEntity.ok()
                .headers(tokenCookies(tokens))
                .body(BaseResponse.success(200, "토큰 재발급에 성공했습니다.", null));
    }

    @Operation(
            summary = "[ 사용자 | Refresh 쿠키 | 로그아웃 ]",
            description =
                    """
                    **Parameters** 없음
                    **Returns (쿠키)** 0초짜리 쿠키 두 개 → 브라우저에서 지워짐. 토큰이 없어도 200
                    """)
    @PostMapping("/logout")
    public ResponseEntity<BaseResponse<Void>> logout(HttpServletRequest request) {
        tokenService.revoke(jwtProvider.resolveRefreshToken(request));
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.SET_COOKIE, jwtCookieWriter.expire(TokenType.ACCESS_TOKEN).toString());
        headers.add(HttpHeaders.SET_COOKIE, jwtCookieWriter.expire(TokenType.REFRESH_TOKEN).toString());
        return ResponseEntity.ok()
                .headers(headers)
                .body(BaseResponse.success(200, "로그아웃에 성공했습니다.", null));
    }

    private HttpHeaders tokenCookies(TokenResponse tokens) {
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.SET_COOKIE, jwtCookieWriter.accessCookie(tokens.accessToken()).toString());
        headers.add(HttpHeaders.SET_COOKIE, jwtCookieWriter.refreshCookie(tokens.refreshToken()).toString());
        return headers;
    }
}
