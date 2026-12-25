# 마이위키

메모를 쓰면 AI가 내 위키의 알맞은 문서에 정리해 주는 1인용 안드로이드 앱이다.

- AI는 내 ChatGPT 요금제를 쓴다(Sign in with ChatGPT). 별도 서버는 없다.
- AI는 내 메모에 있는 사실만 쓰고, 원본 메모는 고치지 않는다. 웹은 문서에서 "조사해서 채우기"를 눌렀을 때만 찾고, 출처와 확인한 날을 적는다.

## 지금 되는 것

- 1단계: ChatGPT 로그인과 유지, 모델 고르기
- 2단계: 글쓰기와 초안 자동 저장, 문서 보기와 고치기, 분류, 초성 검색, 역사와 되돌리기, 공유로 받기, 사진, 파일로 내보내기
- 3단계: AI 정리. 메모를 알맞은 문서에 넣고 앞선 기록과 엮어 글과 표로 정리한다. 이웃 문서도 고친다. 써 둔 마크다운 문서는 글을 그대로 두고 자리만 찾는다. zip으로 한꺼번에 넣을 수 있고, 위키 전체를 문서 하나씩 새 형식으로 다시 짤 수 있다. 문서를 지울 때는 그 문서를 가리키던 링크와 안내 문장도 함께 치우거나 다른 문서로 돌린다. 웹 조사, 문서별 되돌리기, 끊겨도 이어 하기, 단락 다듬기, 사실 바로잡기, 품질 시험

구글 드라이브 백업(4단계)은 아직 없다.

## AI 정리가 도는 순서

1. 메모와 "정리할 일"을 한 번에 저장한다. 여기까지는 인터넷이 없어도 된다.
2. 찾기(위키가 작으면 생략) → 쓰기 → 검수. 단계마다 저장해 두고, 앱이 꺼지면 WorkManager가 이어서 한다.
3. 숫자, 날짜, 주소, 출처는 코드로 다시 검사한다. 합계와 평균은 AI가 적은 계산식을 코드로 다시 계산한다. 걸리면 한 번 다시 쓰게 하고, 또 걸리면 메모를 쓴 그대로 넣는다.
4. 바뀐 문서를 한꺼번에 반영한다. 그 사이 내가 고친 문서가 있으면 덮어쓰지 않고 다시 한다.

프롬프트는 `core/.../tidy/Prompts.kt`에 있다. 고치면 `PROMPT_VERSION`을 올리고, 앱의 설정 → 품질 시험에서 지어낸 위키(`lab-wiki.md`)와 메모 40개(`lab.json`, 둘 다 `core/src/main/resources/`)로 다시 잰다.

## 구조

| 위치 | 내용 |
|---|---|
| `core/` | 화면 없이 도는 부분. 위키 규칙(`wiki/`), AI 정리 규칙(`tidy/`), ChatGPT 로그인, AI 통신 |
| `core/src/testFixtures` | 테스트에 쓰는 가짜 OpenAI 서버 |
| `app/` | 안드로이드 화면, 저장, 정리 작업 대기열, 로그인 중 서비스 |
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
