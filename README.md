# 마이위키

메모를 쓰면 AI가 내 위키의 알맞은 문서에 정리해 주는 1인용 안드로이드 앱이다.

- AI는 내 ChatGPT 요금제를 쓴다(Sign in with ChatGPT). 별도 서버는 없다.
- AI는 내 메모에 있는 사실만 쓰고, 원본 메모는 고치지 않는다.

## 지금 되는 것

- 1단계: ChatGPT 로그인과 유지, 모델 고르기, 연결 시험
- 2단계: 글쓰기와 초안 자동 저장, 문서 보기와 고치기, 분류, 초성 검색, 역사와 되돌리기, 공유로 받기, 사진, 파일로 내보내기

AI 정리(3단계)와 구글 드라이브 백업(4단계)은 아직 없다.

## 구조

| 위치 | 내용 |
|---|---|
| `core/` | 화면 없이 도는 부분. 위키 규칙(`wiki/`), ChatGPT 로그인, AI 통신 |
| `core/src/testFixtures` | 테스트에 쓰는 가짜 OpenAI 서버와 지어낸 예시 위키 |
| `app/` | 안드로이드 화면, 암호화 저장, 로그인 중 서비스 |
| `app/schemas/` | 배포한 데이터베이스 구조. 새 버전이 옛 데이터를 여는지 검사할 때 쓴다 |
| `docs/design/` | 디자인 토큰과 규칙, 아이콘 원본 |

## 빌드

JDK 21과 Android SDK가 필요하다.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
./gradlew :app:recordRoborazziDebug   # 화면을 일부러 바꿨을 때 기준 그림을 새로 저장
./gradlew :app:assembleDebug
```

푸시하면 GitHub Actions가 테스트한 뒤 APK를 만든다(Actions → 실행 기록 → `mywiki-apk`). `v`로 시작하는 태그를 올리면 Releases에 올라간다.

서명에는 저장소 Secrets 두 개를 쓴다. 키 파일은 저장소에 넣지 않는다. **키를 잃어버리면 설치된 앱을 업데이트할 수 없으므로** 다른 곳에도 보관한다.

- `KEYSTORE_BASE64`: PKCS12 키 파일(별칭 `mywiki`)을 base64로 바꾼 글
- `KEYSTORE_PASSWORD`: 키 파일의 비밀번호

## 글꼴

Wanted Sans (SIL Open Font License 1.1, `app/src/main/assets/licenses/WantedSans-OFL.txt`)
