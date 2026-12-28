# 테스트 작성 계획 (test-plan.md)

> 상태: **완료** (2026-12-28)
> 작성일: 2026-12-23
> 목적: CI(GitHub Actions + JaCoCo + SonarQube Cloud) 도입에 맞춰 위험도 높은 로직부터 테스트를 채운다.

---

## 0. 원칙

- **우선순위 = 깨졌을 때 피해** (돈·수량 정합성 > 인증/보안 > 단순 CRUD).
- 커버리지 % 채우기용 테스트(getter, DTO, 단순 조회)는 작성하지 않는다.
- Lua 스크립트는 mock으로 검증 불가 → **실제 Redis(CI의 valkey service)** 로 테스트.
- 서비스의 분기/예외는 **Mockito 단위 테스트**로 빠르게.
- Sonar 품질 게이트는 커버리지가 쌓일 때까지 **branch protection 필수 체크에서 제외** (테스트 job만 필수).

## 1. 테스트 종류와 위치

| 종류 | 방식 | 인프라 |
|---|---|---|
| 순수 단위 | `new` 로 직접 생성 | 없음 |
| 서비스 단위 | `@ExtendWith(MockitoExtension.class)` + `@Mock`/`@InjectMocks` | 없음 |
| Redis 통합 | `@SpringBootTest` (또는 `@DataRedisTest`) + `StringRedisTemplate` + 실제 Lua | CI valkey service / 로컬 docker-compose |

- 위치: `src/test/java/com/shareCart/project/...` 에 원본 패키지 구조 그대로.
- Redis 통합 테스트는 각 테스트마다 사용 키를 정리(`@AfterEach` 에서 delete)해 서로 간섭하지 않게 한다.

---

## 2. 대상 및 케이스 (우선순위 순)

### P1. `alloc.lua` — 할당 핵심 로직 (Redis 통합)

KEYS: `dedup`, `zset:{itemId}`, `total:{itemId}`, `dirty:items` / ARGV: requestId, participantId, delta, cap, itemId

| # | 케이스 | 기대 |
|---|---|---|
| 1 | 정상 증가 (delta > 0, 총량 이내) | `1`, zset 점수·total 증가, dirty set에 itemId 추가 |
| 2 | 같은 dedupKey 재요청 | `-1`, 값 변화 없음 |
| 3 | 본인 수량보다 많이 감소 | `-2`, 값 변화 없음 |
| 4 | cap 초과 증가 | `-3`, 값 변화 없음 |
| 5 | cap에 정확히 도달 (total + delta == cap) | `1` (경계값) |
| 6 | 정상 감소 | `1`, zset·total 감소 |
| 7 | TTL 설정 | zset/total ≈ 604800s, dedup ≈ 86400s (`> 0` 확인) |

### P2. 동기화 Lua — `claimDirtyItems` / `ackProcessingItem` / `recoverProcessingItems` (Redis 통합)

| # | 케이스 | 기대 |
|---|---|---|
| 1 | claim: dirty에 N개 → limit만큼 꺼내 processing zset에 claimedAt 점수로 등록 | 반환 목록 == processing 멤버 |
| 2 | claim: 이미 processing에 있는 item | 반환에 없음, dirty set에 다시 들어감 |
| 3 | ack: claimedAt 일치 | `1`, processing에서 제거 |
| 4 | ack: claimedAt 불일치(다른 인스턴스가 재claim) | `0`, 제거 안 됨 |
| 5 | recover: 점수 ≤ cutoff | processing → dirty 로 이동 |
| 6 | recover: 점수 > cutoff | 변화 없음 |

> 다중 ECS 태스크 안전성의 근거가 되는 스크립트들이므로 4번은 반드시 포함.

### P3. `AllocationFlusher.flush` (Mockito)

| # | 케이스 | 기대 |
|---|---|---|
| 1 | itemId가 숫자 아님 | `true`, mapper 호출 없음 |
| 2 | zset 비어있음/null | `true`, mapper 호출 없음 |
| 3 | 일부 엔트리 participantId 파싱 실패 | 정상 엔트리만 upsert |
| 4 | 정상 | `upsertAllocationBatch` 에 올바른 VO 목록 전달, `true` |
| 5 | mapper 예외 | `false` (재시도 대상으로 남음) |

### P4. `JwtTokenProvider` (순수 단위) — **첫 테스트로 추천** (CI/JaCoCo 동작 확인용)

| # | 케이스 | 기대 |
|---|---|---|
| 1 | access token 생성 → validate | subject=email, role·tokenVersion claim 일치 |
| 2 | 만료된 토큰 (expiration 음수/0으로 생성) | `Optional.empty()` |
| 3 | 다른 secret으로 서명된 토큰 | `Optional.empty()` |
| 4 | 변조/쓰레기 문자열, 빈 문자열 | `Optional.empty()` |
| 5 | 32바이트 미만 secret으로 생성 | 생성자에서 예외 (`WeakKeyException`) |

### P5. `AuthService` / `RefreshTokenService` (Mockito)

| # | 대상 | 케이스 | 기대 |
|---|---|---|---|
| 1 | login | 없는 이메일 / 비밀번호 불일치 | `IllegalArgumentException` |
| 2 | login | 정상 | refresh token 저장 호출, 응답에 토큰 포함 |
| 3 | reissue | 유효하지 않은 토큰 | `IllegalArgumentException` |
| 4 | reissue | 저장된 refresh와 불일치(로그아웃 후 등) | `IllegalArgumentException` |
| 5 | reissue | 정상 | 현재 tokenVersion으로 access token 발급 |
| 6 | logout | 호출 | `increaseTokenVersion` → `delete` 순서 호출 |
| 7 | RefreshTokenService.save | TTL 단위 | **refresh-expiration(ms)과 같은 단위로 저장되는지** (아래 ⚠ 참고) |

> ⚠ **발견된 버그 (테스트 작성 시 실패 예상)**: `RefreshTokenService.save` 가 `TimeUnit.MICROSECONDS` 를 사용.
> `increaseTokenVersion` 은 `MILLISECONDS` 를 사용하므로 refresh token TTL이 의도의 1/1000 로 저장됨
> (예: 7일 설정 → 약 10분). 테스트 7번으로 고정 후 `MILLISECONDS` 로 수정 필요.

### P6. `RoomParticipantServiceImpl.joinRoom` / `allocateItem`, `UserService.signup` (Mockito)

| # | 대상 | 케이스 | 기대 |
|---|---|---|---|
| 1 | joinRoom | 없는 사용자 / 없는 방 | `IllegalArgumentException` |
| 2 | joinRoom | 이미 참여 | `IllegalStateException` |
| 3 | joinRoom | `increaseParticipants` == 0 (정원 초과) | 예외 |
| 4 | joinRoom | insert 시 `DataIntegrityViolationException` (동시 중복 참여) | `IllegalStateException` 으로 변환 |
| 5 | allocateItem | 미참여자 / 다른 방의 item | 예외 |
| 6 | allocateItem | Lua 결과 -1 | 예외 없이 리턴 (멱등) |
| 7 | allocateItem | Lua 결과 -2 / -3 / null | 각 메시지의 `IllegalStateException` |
| 8 | allocateItem | `RedisConnectionFailureException` | 사용자용 메시지로 변환 |
| 9 | allocateItem | delta 계산 | `step * stepQty` 가 Lua ARGV로 전달 |
| 10 | signup | 중복 이메일 | `IllegalStateException` |
| 11 | signup | 기존 town 재사용 / 신규 town 생성 | 분기별 `townMapper` 호출 확인 |

---

## 3. 제외 (지금은 작성하지 않음)

- `RoomServiceImpl.getRoomList`, `createRoom` 정상 흐름, `RoomItemServiceImpl.updateItemDetails`
- Controller / DTO / VO / Mapper XML 단독 테스트
- `restoreIfMissing` (DB→Redis 복원): DB 스키마가 CI에 필요해지는 시점에 Mapper 통합 테스트와 함께
- `SyncScheduler` 자체 (스케줄 타이밍): P2 스크립트 테스트로 핵심 보장

## 4. 진행 순서

1. **P4** — 인프라 없이 CI + JaCoCo 리포트 생성 확인
2. **P1, P2** — CI에 valkey service 붙여 Lua 검증
3. **P5** — refresh token TTL 버그 테스트로 고정 후 수정 (별도 PR)
4. **P3, P6** — Mockito로 분기 채우기
5. 커버리지가 안정되면 Sonar 품질 게이트를 branch protection 필수 체크로 전환
