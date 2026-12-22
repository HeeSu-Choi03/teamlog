# 팀로그 (teamlog)

팀 단톡·회의 기록을 올리면 결정이 어떻게 바뀌었는지 정리하고, 이후 대화에서 결정과 어긋난 말을 짚어 주는 서비스.

## 구성
| 폴더 | 내용 |
|---|---|
| `backend/` | Spring Boot 4 (Kotlin, Java 21) API. PostgreSQL + pgvector |
| `parser-ts/` | 카카오톡 내보내기 파서의 브라우저용 TypeScript 구현 |
| `fixtures/` | 두 파서가 함께 쓰는 테스트 파일과 정답. 합성 예시만 |

카톡 파서는 서버(Kotlin)와 브라우저(TS) 두 벌이다. 개인정보 처리 방식에 따라 브라우저에서 먼저 파싱해야 할 수 있어서다.
두 구현은 `fixtures/kakao/*.expected`로 같은 결과를 내는지 CI에서 매번 확인한다.

## 로컬 실행
```bash
docker compose up -d              # DB
(cd backend && ./gradlew test)    # 서버 테스트
(cd parser-ts && npm test)        # 브라우저 파서 테스트 (Node 24)
```

서버를 http로 띄울 때는 로그인 쿠키가 붙도록 Secure를 끈다(운영 기본값은 켜짐):
```bash
(cd backend && ./gradlew bootRun --args='--spring.profiles.active=local --teamlog.cookie-secure=false')
```

## 상태
초기 개발 중. 배포하지 않음.
