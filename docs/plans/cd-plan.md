# CD 구축 계획 (cd-plan.md)

> 상태: **검토 대기**
> 작성일: 2026-12-28
> 목적: `main`에 머지된 코드를 AWS dev에 자동 배포하고, 검증한 **같은 이미지**를 승인 후 prod에 배포한다.

---

## 0. 원칙

- **한 번 빌드, 여러 번 배포**: prod용으로 다시 빌드하지 않는다. dev에서 확인한 이미지를 그대로 쓴다.
- **환경 차이는 주입으로만**: 코드와 이미지는 같고, 접속 정보와 비밀값만 다르다.
- **장기 비밀키를 저장하지 않는다**: GitHub에 AWS Access Key를 두지 않는다.
- **실패하면 이전 버전으로 돌아간다**: 단, DB는 돌아가지 않으므로 마이그레이션은 하위 호환으로 작성한다.

## 1. 전체 흐름

```
PR → test (기존 CI) → main 머지 → test
                                   ↓
                     deploy-dev: 이미지 빌드 → ECR 푸시(커밋 SHA) → ECS dev
                                   ↓
                              dev에서 확인
                                   ↓ 수동 승인
                     deploy-prod: 같은 SHA 이미지 → ECS prod
```

## 2. 환경 구성

| | 로컬 | AWS dev | AWS prod |
|---|---|---|---|
| 용도 | 개발 | 배포·연동 검증 | 실제 서비스, 시연 |
| 배포 | `bootRun` | `main` 머지 시 자동 | 수동 승인 후 |
| ECS 태스크 | - | 1개 | 1개 |
| MySQL / Valkey | docker-compose | dev 전용 | prod 전용 |
| 설정값 | `application-secret.yaml` | Secrets Manager (dev) | Secrets Manager (prod) |

- **공유**: ECR, ECS 클러스터, ALB (도메인으로 dev/prod 구분)
- **분리**: ECS 서비스, DB, Valkey, 비밀값, 보안 그룹
- Valkey를 공유하면 `dirty:items` 같은 키가 겹쳐, dev 앱이 prod 할당 데이터를 가져가 dev DB에 쓰려고 할 수 있다. **반드시 분리한다.**

## 3. 무엇을, 왜 사용하는가

| 기술 | 역할 | 사용하는 이유 | 대안과 선택하지 않은 이유 |
|---|---|---|---|
| **GitHub Actions** | 배포 자동화 | CI가 이미 있어 `needs: test`로 테스트 통과를 배포 조건으로 걸 수 있다 | Jenkins: 서버를 따로 운영해야 함 |
| **Docker 이미지 + ECR** | 배포 단위와 저장소 | dev와 prod에서 같은 실행 환경을 보장하고, IAM으로 ECS와 바로 연동된다 | Docker Hub: 별도 인증 관리 필요 |
| **ECS Fargate** | 컨테이너 실행 | 서버(OS) 관리 없이 헬스체크, 재시작, 롤링 배포, 롤백을 제공한다 | EC2 + Compose: 더 저렴하지만 배포·복구를 직접 구현해야 함<br>EKS: 앱 1개에는 과함 |
| **ALB** | 외부 진입점 | HTTPS 처리, 정상 태스크에만 트래픽 전달, 무중단 교체 | 태스크 직접 노출: 배포마다 IP가 바뀜 |
| **RDS MySQL 8.0** | DB | 백업과 복구를 맡길 수 있고, 로컬·CI와 버전이 같다 | 컨테이너 MySQL: 백업과 데이터 보존을 직접 책임져야 함 |
| **ElastiCache Valkey** | 토큰, 할당, 락 | 태스크가 교체돼도 상태가 유지된다. 로컬·CI와 같은 엔진이다 | 앱 내부 메모리: 배포할 때마다 유실 |
| **Secrets Manager** | 비밀값 보관 | 이미지와 git에 비밀값이 남지 않고, 환경별 접근 권한을 나눌 수 있다 | GitHub Secrets: 앱 실행 시점 값까지 GitHub에 두게 됨 |
| **OIDC + IAM Role** | GitHub → AWS 인증 | 배포할 때만 임시 권한을 받아, 유출될 장기 키가 없다 | Access Key: 유출되면 폐기할 때까지 유효 |
| **GitHub Environment** | 승인과 이력 | prod 배포 전 승인을 강제하고, 누가 언제 배포했는지 남는다 | 별도 배포 브랜치: 브랜치 관리가 늘어남 |
| **Flyway** | 스키마 변경 | 이미 도입됨. 환경별 DB 스키마를 같은 이력으로 맞춘다 | 수동 SQL: 환경마다 스키마가 어긋남 |

**롤링 배포를 쓰는 이유**: 태스크가 1개여도 최소 100% / 최대 200%로 두면 새 태스크가 정상으로 확인된 뒤 기존 태스크를 내린다. Blue/Green은 구성이 더 복잡해 지금은 쓰지 않는다.

## 4. 진행 순서

### P1. 앱 수정 (AWS 없이 가능) — 완료 (2026-12-28)

| # | 작업 | 이유 |
|---|---|---|
| 1 | `RedisConfig`를 삭제하고 Spring Boot 자동 설정 사용 | 기존에는 host/port/password만 읽어 TLS를 켤 수 없고, `timeout` 설정도 적용되지 않았다 |
| 2 | ALB 헬스체크용 `/actuator/health/liveness`를 `SecurityConfig`에서 허용 | `/actuator/health`는 DB·Redis 상태를 포함해, Redis가 잠깐 끊겨도 태스크가 교체될 수 있다 |
| 3 | `HealthEndpointTest`에 liveness 케이스 추가 | 토큰 없이 200인지, 다른 actuator 경로는 계속 막히는지 확인 |

### P2. AWS dev 구축 (콘솔, 1회)

1. **AWS Budgets 알림부터 설정**
2. ECR 생성 (태그 덮어쓰기 금지, 오래된 이미지 자동 삭제)
3. 네트워크: ALB만 외부 공개. 태스크는 ALB에서만, DB·Valkey는 태스크에서만 접근 허용
4. RDS, ElastiCache 생성. Valkey는 **TLS 사용, `maxmemory-policy=noeviction`**
5. Secrets Manager에 dev 비밀값 등록 (로컬 값 재사용 금지)
6. ECS 클러스터, 태스크 정의, 서비스 생성. **배포 서킷 브레이커와 자동 롤백 활성화**
7. OIDC용 IAM Role 생성. `repo:1suk/sharePlatform:environment:dev`만 허용

앱에 주입할 값 (`ci.yml`과 같은 이름):

| 구분 | 환경변수 |
|---|---|
| 비밀값 | `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_DATA_REDIS_PASSWORD`, `JWT_SECRET` |
| 일반값 | `SPRING_DATASOURCE_URL`, `SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT`, `SPRING_DATA_REDIS_SSL_ENABLED`, `SPRING_DATA_REDIS_TIMEOUT`(2000ms), `JWT_ACCESSEXPIRATION`, `JWT_REFRESHEXPIRATION` |

> `baseline-on-migrate`는 테이블이 이미 있는 로컬 DB용이다. AWS의 빈 DB에는 **설정하지 않는다**.

### P3. `ci.yml`에 `deploy-dev` 추가

- 조건: `needs: test` + `main` push일 때만
- 순서: `bootJar` → 이미지 빌드 → SHA 태그로 ECR 푸시 → 태스크 정의의 이미지 교체 → ECS 배포 → 안정화 대기
- `id-token: write` 권한은 배포 job에만 부여
- `concurrency`로 동시 배포 방지 (진행 중인 배포는 취소하지 않음)
- 외부 액션은 기존 `ci.yml`처럼 커밋 SHA로 고정
- 마지막에 **실행 중인 태스크 정의가 방금 배포한 버전인지 확인**한다. 자동 롤백 후에도 서비스는 "안정" 상태가 되므로, 확인하지 않으면 실패한 배포가 성공으로 보일 수 있다.

### P4. dev 검증

| # | 케이스 | 기대 |
|---|---|---|
| 1 | 정상 배포 | Flyway 적용, 회원가입 → 로그인 → 방 생성 → 할당 동작 |
| 2 | 배포 중 반복 요청 | 5xx 없음 |
| 3 | 시작에 실패하는 버전 배포 | 이전 버전으로 자동 롤백, 워크플로는 **실패**로 표시 |
| 4 | 할당 직후 배포 | 할당 데이터가 유실되지 않고 DB에 반영 |
| 5 | (선택) 태스크를 잠시 2개로 증가 | claim/ack로 중복 처리 없이 동기화 |

### P5. prod 추가

1. dev와 같은 구성으로 prod 전용 리소스와 IAM Role 생성
2. GitHub Environment `production`: 승인자 지정, `main`에서만 배포 허용
3. `deploy-prod` job 추가: `needs: deploy-dev`, 빌드 없이 같은 SHA 이미지 배포
4. P4의 1~4번을 데이터가 쌓이기 전에 한 번 더 확인

## 5. 주의사항

- **Flyway와 롤백**: 마이그레이션은 앱 시작 시 실행되고, 앱을 롤백해도 스키마는 그대로다. 컬럼 삭제·이름 변경은 "추가 → 코드 전환 → 다음 배포에서 삭제"로 나눈다.
- **DDL 승인**: 배포가 곧 DDL 실행이다. dev는 **PR 머지**, prod는 **배포 승인**을 명시적 승인으로 본다.
- **`noeviction`이 필요한 이유**: 할당 데이터는 DB에 반영되기까지 30초 이상 Valkey에만 있을 수 있다. 다른 정책이면 메모리가 부족할 때 삭제될 수 있다.
- **남는 위험**: `noeviction`은 Valkey 노드 장애까지 막지 못한다. 이때 아직 DB에 반영되지 않은 할당은 유실될 수 있다.
- **태스크 1개의 한계**: 배포 중에는 무중단이지만, 태스크가 갑자기 죽으면 새로 뜰 때까지 중단된다. 필요해지면 태스크 수를 2로 올린다.
- **비용**: ALB, RDS, ElastiCache는 트래픽이 없어도 요금이 나온다. prod는 검증·시연 기간에만 유지하는 것도 가능하다.

## 6. 제외 (지금은 하지 않음)

- Blue/Green, Canary 배포, 오토스케일링
- Terraform: 콘솔로 한 번 구성해 본 뒤 필요하면 전환
- 별도 staging: AWS dev가 그 역할을 한다
- 모니터링 도구: 우선 CloudWatch Logs만 사용

## 7. 결정 필요

| # | 항목 | 추천 |
|---|---|---|
| 1 | 도메인 | 구매. 로그인 비밀번호가 오가므로 HTTPS가 필수이고, 인증서와 dev/prod 구분에 필요 |
| 2 | 월 예산 한도 | P2 시작 전에 AWS 요금 계산기로 확인 후 결정 |
| 3 | prod 유지 기간 | 검증·시연 기간에만 유지 |

## 8. 완료 기준

- [ ] `main` 머지만으로 dev에 배포된다
- [ ] prod는 승인 없이는 배포되지 않고, dev와 같은 SHA 이미지를 쓴다
- [ ] 실패한 배포가 자동 롤백되고 워크플로에 실패로 표시된다
- [ ] GitHub과 이미지에 AWS 장기 키나 운영 비밀값이 없다
