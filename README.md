<div align="center">

# 📟 monitoring — 실적 상시 모니터링

**보고 싶은 실적을 쿼리로 미리 정해 두면, 주기적으로 조회해서 창에 계속 띄워 둔다.**
DB 툴을 열고 쿼리를 돌리고 결과를 기다리는 일을 하루에 수십 번 하지 않으려고 만들었다.

![Java](https://img.shields.io/badge/Java%2017+-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Swing](https://img.shields.io/badge/UI-Swing-5382A1?style=flat-square)
![JDBC](https://img.shields.io/badge/DB-JDBC%20(Tibero%20%C2%B7%20Oracle%20%C2%B7%20%E2%80%A6)-4479A1?style=flat-square)
![Single file](https://img.shields.io/badge/source-Monitor.java%20200%EC%A4%84-success?style=flat-square)

</div>

## 왜 만들었나

물류센터 구축 현장에서 장비(WCS)와 WMS 사이 인터페이스를 맞추다 보면, 실적이 제대로 들어왔는지 하루에도 몇십 번씩 확인해야 한다. 배치가 할당됐는지, 팔레트 실적이 올라왔는지, 라인이 멈췄는지.

그때마다 DB 툴을 열고, 쿼리를 찾아 붙이고, 날짜를 고치고, 결과를 기다렸다. 한 번은 별것 아닌데 하루 종일 반복하면 흐름이 계속 끊긴다. 그리고 "지금 들어왔어요?"라는 질문에 바로 답을 못 한다.

그래서 방향을 바꿨다. **보고 싶은 걸 미리 쿼리로 정해 두고, 프로그램이 알아서 계속 조회해서 띄워 두게 했다.** 창 하나를 옆에 켜 두면 언제든 최신 결과가 보이고, 누가 물어보면 바로 피드백을 줄 수 있다.

## 하는 일

- 등록한 SQL마다 **탭**이 하나씩 생기고, 각자 **설정한 주기(분 단위)마다 자동으로 실행**해 표로 보여 준다. 다음 실행까지 남은 시간도 표시한다.
- **SQL 관리 탭**에서 SQL을 이름(SQL ID)과 함께 등록·수정·삭제하고 실행주기를 분 단위로 정한다. 내용은 `queries.properties`에 저장된다.
- **조회일자는 기본이 오늘.** 체크를 풀면 과거 날짜(YYMMDD)를 넣어 볼 수 있다. 쿼리 안의 날짜 조건은 프로그램이 알아서 바꿔 넣는다.
- **수동 실행** 버튼으로 주기와 상관없이 바로 조회할 수 있다.
- 조회는 별도 스레드에서 돌아서 화면이 멈추지 않는다. 실패하면 **이전 결과는 그대로 두고** 아래에 에러만 띄운다.
- SQL을 저장하면 바로 다시 조회한다. 컬럼이 바뀌면 표도 알아서 다시 그린다.

## 실행

1. JDK 17 이상을 준비한다.
2. 쓰는 DB의 JDBC 드라이버 jar를 `lib/`에 넣는다. (Tibero, Oracle 등. 드라이버는 라이선스 때문에 저장소에 포함하지 않는다)
3. `db.properties.example`을 `db.properties`로 복사하고 접속 정보를 채운다. 이 파일은 커밋되지 않는다.
4. `run.bat`을 실행한다. 최초 실행 때는 `모니터링쿼리.SQL`이 첫 SQL로 등록되고 `queries.properties`가 자동 생성된다.
5. **SQL 관리 탭**에서 보고 싶은 실적 쿼리를 등록하고 실행주기(분)를 정한다. `TO_CHAR(REG_DT, 'YYMMDD') = '......'` 조건은 남겨 둔다.

`queries.properties`에는 실제 쿼리가 들어가므로 커밋되지 않는다. 형식은 `queries.properties.example`을 참고한다.

```properties
url=jdbc:tibero:thin:@HOST:PORT:SID
username=USER
password=CHANGE_ME
driver=com.tmax.tibero.jdbc.TbDriver   # Oracle이면 oracle.jdbc.OracleDriver
sql.file=모니터링쿼리.SQL    # 최초 실행 때 첫 SQL로 등록할 파일
interval.seconds=300        # 첫 SQL의 실행주기 초기값(분 = 초/60). 이후에는 화면에서 관리
title=인터페이스 실적 모니터링
```

창 없이 접속과 쿼리만 점검하려면:

```bat
javac -encoding UTF-8 -d out Monitor.java
java -cp "out;lib\*" Monitor --once
```

> 저장소의 `모니터링쿼리.SQL`은 구조만 보여 주는 예시다. 실제 현장 테이블명과 코드는 뺐다.

## 만들면서 알게 된 것

- 조회가 느린 게 문제가 아니었다. 매번 "조회하러 가는" 게 문제였다. 결과를 미리 띄워 두니까 확인이 일이 아니게 됐다.
- 쿼리는 코드 밖 파일로 뺐다. 현장에서 보고 싶은 게 매일 바뀌는데, 그때마다 다시 빌드할 수는 없다.
- 조회가 실패해도 화면을 비우지 않았다. 네트워크가 잠깐 끊겼다고 방금 보던 결과까지 사라지면 오히려 더 불안하다.
