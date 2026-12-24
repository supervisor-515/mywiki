package com.supervisor515.mywiki.ui

import com.supervisor515.mywiki.Problem
import com.supervisor515.mywiki.ProblemKind
import com.supervisor515.mywiki.signin.SignInStatus

const val USAGE_URL = "https://chatgpt.com/settings/usage"

fun Problem.message(): String = when (kind) {
    ProblemKind.SIGN_IN_AGAIN -> "로그인이 풀렸어요. 다시 연결해 주세요."
    ProblemKind.USAGE_LIMIT -> "ChatGPT 사용 한도에 닿았어요. ChatGPT 설정에서 한도를 확인해 주세요."
    ProblemKind.NOT_ALLOWED -> "이 계정으로는 앱에서 요금제를 쓸 수 없어요."
    ProblemKind.TEMPORARY -> "지금은 연결할 수 없어요. 인터넷을 확인하고 잠시 뒤 다시 해 주세요."
    ProblemKind.INCOMPLETE -> "답변이 중간에 끊겼어요. 다시 해 주세요."
    ProblemKind.BUG -> "앱이 보낸 요청에 문제가 있어요. 아래 코드를 알려 주세요."
}

fun SignInStatus.Failed.message(): String = when (reason) {
    SignInStatus.Reason.DENIED -> "ChatGPT에서 연결을 허용하지 않았어요."
    SignInStatus.Reason.DIFFERENT_ACCOUNT ->
        "전에 쓰던 계정이 아니에요. 계정을 바꾸려면 ‘다른 계정으로 연결’을 눌러 주세요."
    SignInStatus.Reason.NETWORK -> "로그인 결과를 확인하지 못했어요. 인터넷을 확인하고 다시 해 주세요."
    SignInStatus.Reason.NO_BROWSER -> "로그인 화면을 열 브라우저가 없어요. 크롬 같은 브라우저를 설치해 주세요."
    SignInStatus.Reason.TIMEOUT -> "시간이 지나 로그인을 멈췄어요. 다시 해 주세요."
    SignInStatus.Reason.OTHER -> "로그인을 마치지 못했어요. 다시 해도 안 되면 아래 코드를 알려 주세요."
}
