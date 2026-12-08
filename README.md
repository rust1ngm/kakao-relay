# 카톡 중계

안드로이드 태블릿에 로그인한 카카오톡(서브 기기)의 알림을 읽어 개인 웹페이지로 보내고,
웹페이지에서 쓴 답장을 태블릿 알림의 '답장' 기능으로 보냅니다.

```
카카오톡 → 태블릿(중계 앱) ⇄ Firebase Realtime Database ⇄ 웹페이지(GitHub Pages)
```

- `app/` 안드로이드 중계 앱 (GitHub Actions가 빌드해 Releases의 `latest`에 `kakao-relay.apk`로 올림)
- `web/` 웹페이지 (GitHub Pages로 배포)
- `config/firebase-config.json` Firebase 웹 앱 설정 (공개되어도 되는 값)
- `database.rules.json` 데이터베이스 규칙 (`YOUR_UID`를 내 계정 UID로 바꿔 Firebase 콘솔에 붙여넣기)

## 한계
- 태블릿에 그 방의 알림이 한 번 와야 답장할 수 있습니다. 새 대화는 시작할 수 없습니다.
- 사진·파일은 보내거나 받을 수 없습니다. 사진은 "(사진)"으로 표시됩니다.
- 태블릿에서 채팅방을 열어 두면 그 방은 알림이 오지 않아 중계되지 않습니다.
- 카카오가 허용한 방식이 아니므로 계정 제재 위험이 있습니다. 개인적으로만 쓰세요.
