<div align="center">

<img src="https://raw.githubusercontent.com/dangdang-2026/.github/main/profile/assets/logo.png" width="120" alt="당당 로고" />

# 당당 Backend

**병원에서 받은 기준을 하루 일정으로 바꿔 주는<br/>당당의 API 서버예요**

[![Swagger](https://img.shields.io/badge/API_문서-Swagger-85EA2D?style=for-the-badge&logo=swagger&logoColor=black)](https://api.dang-dang.site/swagger-ui.html)
[![Service](https://img.shields.io/badge/서비스-dang--dang.site-FBB315?style=for-the-badge)](https://dang-dang.site)
[![CI](https://img.shields.io/github/actions/workflow/status/dangdang-2026/dangdang-be/ci.yml?branch=develop&style=for-the-badge&label=CI)](https://github.com/dangdang-2026/dangdang-be/actions)

[한눈에 보기](#-한눈에-보기) · [구조](#️-구조) · [API](#-api) · [실행하기](#-로컬에서-실행하기) · [배포](#-배포) · [협업 규칙](#-협업-규칙)

</div>

<br/>

## 📌 한눈에 보기

| 영역 | 이렇게 도와요 |
|---|---|
| 🩸 **기록** | 식사와 혈당을 이어서 저장해요.<br/>무엇을 먹고 잰 수치인지 남아요. |
| ⏰ **알림** | 병원 기준 시점에 측정 알림을 보내요.<br/>놓치면 10분 뒤 한 번 더 알려요. |
| 🏥 **진료** | 진료 전에는 기록과 물어볼 것을<br/>리포트 한 장으로 모아 줘요. |
| 💬 **커뮤니티 · 소식** | 산모끼리 나누는 글과<br/>공식 지침 카드뉴스를 다뤄요. |
| 🤖 **AI 보조** | 음식 사진 후보 · 챗봇 · 진료 메모 정리는<br/>내부 AI 서버에 맡겨요. |

> [!IMPORTANT]
> 서버는 **판단하지 않아요.** 혈당이 괜찮은지 판정하거나 권고하는 로직은 두지 않고,
> 기록 · 알림 · 정리만 맡아요.

<br/>

## 🏗️ 구조

<img src="docs/backend-flow.png" width="100%" alt="당당 백엔드 흐름도 — 클라이언트(React PWA) → Nginx → Spring Boot, 그리고 PostgreSQL(pgvector)·Redis·FastAPI AI 서버(내부망)·Kakao 로그인·메일·공공데이터(심평원·식약처) 연동" />

| 부분 | 어떻게 |
|---|---|
| **인증** | JWT(Access · Refresh)를 HttpOnly 쿠키로<br/>이메일 인증 · 카카오 로그인 |
| **측정 알림** | 스케줄러가 30초마다 보낼 알림을 찾아 웹 푸시로<br/>서버가 여러 대여도 한 대만 돌아요 (ShedLock) |
| **앱 안 알림** | 알림함에 새 알림이 생기면 열린 앱으로 바로 (SSE) |
| **DB 스키마** | Flyway 마이그레이션으로만 관리 (`ddl-auto: validate`) |
| **AI 서버** | 밖에 열지 않고 `http://ai:8000`으로만 불러요<br/>동의와 하루 횟수는 Spring이 먼저 확인해요 |

<br/>

## 🧩 API

전체 요청 · 응답은 [Swagger](https://api.dang-dang.site/swagger-ui.html)에 있어요.<br/>
응답은 모두 `BaseResponse`로 감싸고, 에러는 도메인별 코드(`AUTH_40101` 등)로 내려가요.

**기록 · 알림**

| 경로 | 하는 일 |
|---|---|
| `/api/criteria-versions` | 병원 기준 (식후 측정 시간 · 목표) 버전 관리 |
| `/api/today` · `/api/records` | 오늘 화면 · 기록 모아 보기 |
| `/api/meals` · `/api/foods` | 식사 기록 · 음식 검색 · 사진으로 음식 후보 |
| `/api/me/foods` · `/api/me/meal-plan` | 내 음식 · 식단 계획 |
| `/api/readings` · `/api/insulin-logs` | 혈당 기록 · 인슐린 투여 기록 |
| `/api/reminders` · `/api/push-subscriptions` | 측정 알림 · 10분 뒤 다시 · 웹 푸시 구독 |
| `/api/notifications` | 알림함 · 읽음 · 실시간 받기 (SSE) |

**진료 · 출산 · 챗봇**

| 경로 | 하는 일 |
|---|---|
| `/api/care-sites` | 다니는 병원 등록 · 병원 검색 |
| `/api/visits` · `/api/visit-reports` | 진료 일정 · 물어볼 것 · 메모 AI 정리 · 리포트 |
| `/api/me/delivery-date` · `/api/postpartum` | 입원 · 출산 · 산후 검사 알림 · 당졸 |
| `/api/chat/messages` | 당당이에게 물어보기 |

**커뮤니티 · 소식**

| 경로 | 하는 일 |
|---|---|
| `/api/posts` · `/api/comments` | 글 · 댓글 · 공감 · 투표 · 임시 글 · 올리기 전 AI 확인 |
| `/api/me/posts` 외 | 내가 쓴 글 · 댓글 · 공감한 글 · 개수 |
| `/api/community` · `/api/blocks` · `/api/reports` | 프로필 · 안 보기 · 신고 · 이용 제한 · 이의 신청 |
| `/api/cards` · `/api/announcements` | 당당 소식 카드뉴스 · 스플래시 소식 |

**당당 상점**

결제는 없고 판매처 링크로만 보내요.

| 경로 | 하는 일 |
|---|---|
| `/api/products` | 상품 목록 · 상세 · 혈당 후기 · 저당 추천 |
| `/api/products/{id}/like` · `/api/products/{id}/visits` | 찜 · 판매처로 간 기록 |
| `/api/me/shopping-summary` 외 | 내 찜 · 간 기록 · 최근 본 상품 |

**계정 · 운영**

| 경로 | 하는 일 |
|---|---|
| `/api/auth` | 이메일 인증 · 가입 · 로그인 · 카카오 · 토큰 재발급 · 비밀번호 재설정 |
| `/api/me` | 내 정보 · 동의 · 출산 예정일 · 알림 설정 · 탈퇴 |
| `/api/admin/**` | 운영자 전용 — 대시보드 · 회원 · 카드 · 소식 · 신고 처리함 · 이용 제한 |

<br/>

## 🛠️ Tech Stack

<div align="center">

**Language · Framework**<br/>
<img src="https://img.shields.io/badge/Java_21-007396?style=for-the-badge&logo=openjdk&logoColor=white" height="28" alt="Java 21" /> <img src="https://img.shields.io/badge/Spring_Boot_4.1-6DB33F?style=for-the-badge&logo=springboot&logoColor=white" height="28" alt="Spring Boot" /> <img src="https://img.shields.io/badge/Spring_MVC-6DB33F?style=for-the-badge&logo=spring&logoColor=white" height="28" alt="Spring MVC" />

**Data · Cache**<br/>
<img src="https://img.shields.io/badge/PostgreSQL_16-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" height="28" alt="PostgreSQL" /> <img src="https://img.shields.io/badge/pgvector-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" height="28" alt="pgvector" /> <img src="https://img.shields.io/badge/Redis_7-FF4438?style=for-the-badge&logo=redis&logoColor=white" height="28" alt="Redis" /> <img src="https://img.shields.io/badge/Flyway-CC0200?style=for-the-badge&logo=flyway&logoColor=white" height="28" alt="Flyway" /> <img src="https://img.shields.io/badge/Spring_Data_JPA-6DB33F?style=for-the-badge&logo=spring&logoColor=white" height="28" alt="Spring Data JPA" />

**Security · 알림**<br/>
<img src="https://img.shields.io/badge/Spring_Security-6DB33F?style=for-the-badge&logo=springsecurity&logoColor=white" height="28" alt="Spring Security" /> <img src="https://img.shields.io/badge/JWT-000000?style=for-the-badge&logo=jsonwebtokens&logoColor=white" height="28" alt="JWT" /><br/>
<sub>Web Push (VAPID) · SSE · Spring Mail · `@Scheduled` · ShedLock</sub>

**외부 연동 · 문서**<br/>
<img src="https://img.shields.io/badge/Kakao_로그인-FFCD00?style=for-the-badge&logo=kakaotalk&logoColor=191919" height="28" alt="Kakao" /> <img src="https://img.shields.io/badge/Swagger-85EA2D?style=for-the-badge&logo=swagger&logoColor=191919" height="28" alt="Swagger" /><br/>
<sub>심평원 병원정보 · 식약처 음식 DB · Actuator · Dozzle</sub>

**Build · Infra**<br/>
<img src="https://img.shields.io/badge/Gradle-02303A?style=for-the-badge&logo=gradle&logoColor=white" height="28" alt="Gradle" /> <img src="https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white" height="28" alt="Docker" /> <img src="https://img.shields.io/badge/GitHub_Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white" height="28" alt="GitHub Actions" /> <img src="https://img.shields.io/badge/Nginx-009639?style=for-the-badge&logo=nginx&logoColor=white" height="28" alt="Nginx" />

</div>

<br/>

## 📁 폴더 구조

<details>
<summary><b>펼쳐 보기</b></summary>

```text
src/main/java/com/dangdang
├── domain/                 # 도메인별로 나눔 (controller · service · repository · entity · dto · exception)
│   ├── auth/ · user/
│   ├── criteria/ · record/ · reading/ · insulin/
│   ├── meal/ · food/ · myfood/ · mealplan/
│   ├── reminder/           #   + scheduler (측정 알림 발송)
│   ├── push/ · notification/   #   + 웹 푸시 · SSE
│   ├── caresite/ · visit/ · pregnancy/ · postpartum/
│   ├── chat/ · shop/
│   ├── post/ · comment/ · community/ · report/
│   └── card/ · announcement/ · admin/
└── global/
    ├── ai/                 # AI 서버 호출 · 동의 · 하루 횟수 (AiGuard)
    ├── common/             # BaseResponse, BaseTimeEntity
    ├── config/             # Security · CORS · Swagger · Scheduling(ShedLock) · Async
    ├── exception/          # CustomException, GlobalExceptionHandler
    ├── filter/ · security/ # JWT 발급 · 검증

src/main/resources
├── application.yaml        # 공통 설정 (local · prod 프로필 분리)
├── db/migration/           # Flyway (V1__… · V20261124_96__…)
└── mail/                   # 메일 템플릿

docker/
├── docker-compose.local.yml   # 로컬 DB · Redis
├── docker-compose.yml         # 운영 app-blue · app-green · db · redis · ai · dozzle
├── deploy.sh                  # 블루그린 전환
└── .env.example
```

</details>

<br/>

## 💻 로컬에서 실행하기

**필요한 것** — Java 21 · Docker (Gradle은 Wrapper가 있어요)

```bash
git clone https://github.com/dangdang-2026/dangdang-be.git
cd dangdang-be && git switch develop

# 1. DB · Redis 띄우기 (PostgreSQL 5432 · Redis 6379)
docker compose -f docker/docker-compose.local.yml up -d

# 2. 서버 실행 (local 프로필)
./gradlew bootRun --args='--spring.profiles.active=local'
```

| 확인할 곳 | 주소 |
|---|---|
| Swagger | http://localhost:8080/swagger-ui.html |
| Health Check | http://localhost:8080/actuator/health |

- 로컬 DB 기본값은 `dangdang / dangdang / dangdang` (DB명 / 계정 / 비밀번호)예요.
- 테이블은 서버가 켜질 때 Flyway가 만들어요.

```bash
./gradlew test     # 테스트만
./gradlew build    # CI와 같은 검사 (컴파일 + 테스트)
```

<br/>

## 🔐 환경변수

견본은 [`docker/.env.example`](docker/.env.example)에 있어요.<br/>
운영 값은 깃에 올리지 않고 GitHub Secrets(`ENV_PROD` · 개발 서버 `ENV_DEV`)에만 둬요.

| 분류 | 변수 |
|---|---|
| DB · Redis | `DB_URL` `DB_USER` `DB_PASSWORD` `REDIS_HOST` `REDIS_PORT` `REDIS_PASSWORD` |
| 인증 | `JWT_SECRET` `JWT_COOKIE_SECURE` `KAKAO_REST_API_KEY` `KAKAO_CLIENT_SECRET` |
| 웹 푸시 | `VAPID_PUBLIC_KEY` `VAPID_PRIVATE_KEY` `VAPID_SUBJECT` `PUSH_SENDER` |
| 메일 | `MAIL_USERNAME` `MAIL_PASSWORD` `MAIL_SENDER` |
| AI 서버 | `AI_BASE_URL` `INTERNAL_TOKEN` `FOOD_EMBEDDING_FILL_ENABLED` |
| 카드 이미지 | `CARD_IMAGE_STORAGE` `S3_BUCKET` `S3_REGION` `S3_PUBLIC_BASE_URL` `AWS_ACCESS_KEY_ID` `AWS_SECRET_ACCESS_KEY` |
| 외부 API | `HIRA_SERVICE_KEY` `HIRA_SYNC_ENABLED` `MFDS_SERVICE_KEY` `FOOD_SYNC_ENABLED` |
| 프론트 연결 | `FRONT_BASE_URL` `CORS_ALLOWED_ORIGINS` |
| 운영자 화면 | `CORS_ADMIN_ALLOWED_ORIGINS` `ADMIN_ALLOWED_IPS` |

<br/>

## 🚀 배포

```mermaid
flowchart LR
    A["Push · PR"] --> B["CI<br/>./gradlew build"]
    C["develop Push"] --> D1["개발 서버<br/>dev.dang-dang.site"]
    E["main Push"] --> D2["운영 서버<br/>api.dang-dang.site"]
    D1 & D2 --> F["deploy.sh<br/>블루그린 전환"]
```

| 단계 | 하는 일 |
|---|---|
| **CI** | `develop` · `main`에 Push · PR이 생기면 `./gradlew build` |
| **CD** | `develop` → 개발 서버 · `main` → 운영 서버<br/>이미지를 Docker Hub에 올리고 서버의 `deploy.sh` 실행 |
| **무중단 배포** | 쉬던 색(`app-blue` ↔ `app-green`)을 새 이미지로 띄우고<br/>Health Check가 통과하면 Nginx를 넘겨요<br/>실패하면 이전 색 그대로예요 |
| **운영 컨테이너** | `app-blue` · `app-green` (한 번에 하나) · `db` · `redis` · `ai` · `dozzle` |
| **백업** | DB를 매일 새벽 암호화해서 백업하고 7일 보관해요 |

<br/>

## 🤝 협업 규칙

**브랜치**

```text
main        배포 브랜치 — 직접 작업하지 않음, Push되면 자동 배포
└── develop 개발 통합 브랜치 — 작업 브랜치는 여기서 만듦 (Push되면 개발 서버 배포)
    ├── feature/119-fe-requests
    └── fix/105-api-domain
```

- 이름은 `prefix/이슈번호-작업내용` (영문 소문자, `-`로 구분)
- 작업 브랜치 → `develop`은 **Squash and merge** · CI 통과 + 리뷰 1명 승인 후

**커밋** — `:이모지: Type: 작업 내용` &nbsp; 예) `:sparkles: Feat: 이메일 회원가입 기능 구현`

- 한 커밋에는 하나의 변경만 · 메시지는 한국어로 · 끝에 마침표 없이

<details>
<summary><b>Type 16가지 보기</b></summary>

| 이모지 | Type | 설명 | | 이모지 | Type | 설명 |
|:---:|---|---|---|:---:|---|---|
| 🎉 | `Start` | 프로젝트 시작 | | 🔀 | `Merge` | 브랜치 병합 |
| ✨ | `Feat` | 새 기능 | | 🚀 | `Deploy` | 배포 |
| 🐛 | `Fix` | 버그 수정 | | 🚚 | `Rename` | 이름 · 위치 변경 |
| 🚑 | `Hotfix` | 긴급 수정 | | 🔥 | `Remove` | 파일 · 코드 삭제 |
| ♻️ | `Refactor` | 리팩토링 | | ⏪ | `Revert` | 되돌리기 |
| 🔧 | `Settings` | 설정 변경 | | ✅ | `Test` | 테스트 |
| 🗃️ | `Comment` | 주석 | | 📝 | `Docs` | 문서 |
| ➕ | `Dependency/Plugin` | 의존성 추가 | | | | |

</details>

<br/>

## 👥 Team

<div align="center">

| <img src="https://avatars.githubusercontent.com/seungminng123" width="90" /> | <img src="https://avatars.githubusercontent.com/dahyun0423" width="90" /> |
|:---:|:---:|
| **김승민** · [@seungminng123](https://github.com/seungminng123) | **임다현** · [@dahyun0423](https://github.com/dahyun0423) |
| Frontend · Backend | PM · AI · Infra |
| <sub>기록 · 측정 알림<br/>인슐린 기록<br/>진료 리포트<br/>음식 · 식단</sub> | <sub>인증 · 카카오 로그인<br/>당당 상점<br/>커뮤니티 · 소식<br/>운영자 도구</sub> |

</div>

<div align="center">

<br/>

[Frontend](https://github.com/dangdang-2026/dangdang-fe) · **Backend** · [AI](https://github.com/dangdang-2026/dangdang-ai) · [Organization](https://github.com/dangdang-2026)

</div>
