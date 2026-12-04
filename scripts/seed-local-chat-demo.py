"""Add repeatable, fictional lab-chat examples to the isolated local Docker DB."""

import json
import subprocess


CONTAINER = "sebu-v2-local-mysql-1"
MYSQL = [
    "docker", "--context", "desktop-linux", "exec", "-i", CONTAINER, "sh", "-c",
    'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql --default-character-set=utf8mb4 '
    '--batch --raw --skip-column-names -u "$MYSQL_USER" "$MYSQL_DATABASE"',
]

LABS = [
    (71001, "[시연] 망막 영상 AI 연구실", [31, 75, 414],
     "망막 사진에서 당뇨성 망막병증 징후를 분류하는 딥러닝을 연구한다. 영상 분류와 모델 해석을 다룬다. 로컬 기능 확인용 가상 연구실이다."),
    (71002, "[시연] MRI 복원 연구실", [31, 292],
     "잡음이 섞인 MRI 영상을 딥러닝으로 복원하고 촬영 시간을 줄이는 영상 재구성을 연구한다. 로컬 기능 확인용 가상 연구실이다."),
    (71003, "[시연] 의료 영상 분할 연구실", [31, 292, 414],
     "흉부 X선과 CT 영상에서 병변 영역을 구분하는 의료 영상 분할과 분류를 연구한다. 로컬 기능 확인용 가상 연구실이다."),
    (71004, "[시연] 자율주행 시각 연구실", [31, 100, 101],
     "자율주행 자동차의 주행 카메라 영상에서 보행자와 차량을 검출한다. 컴퓨터 비전과 영상 기반 객체 인식을 연구한다. 로컬 기능 확인용 가상 연구실이다."),
    (71005, "[시연] 이동 로봇 경로 연구실", [101, 250],
     "실내 자율 이동 로봇이 장애물을 피하며 목적지로 가는 경로 계획과 주행 제어를 연구한다. 로컬 기능 확인용 가상 연구실이다."),
    (71006, "[시연] 사람과 로봇 협업 연구실", [101, 250, 268],
     "사람의 음성과 몸짓을 이해하는 협동 로봇을 연구한다. 인간과 로봇의 상호작용과 공동 작업을 다룬다. 로컬 기능 확인용 가상 연구실이다."),
]

# Each narrative consists of public-review vocabulary already accepted by disclosure rules.
REVIEWS = [
    ("LOW", "SMALL_AMOUNT", "COOPERATIVE", ["STUDY_RESEARCH_BALANCE", "FREE_ATMOSPHERE"],
     "저는 시험기간에 일정을 조정했다. 팀원과 함께 실험에 참여했다."),
    ("MEDIUM", "SUFFICIENT", "NORMAL", ["PROJECT_OPPORTUNITY", "ACTIVE_FEEDBACK"],
     "저는 프로젝트에 참여했습니다. 교수님께 피드백을 받았습니다."),
    ("HIGH", "SUFFICIENT", "COOPERATIVE", ["RESEARCH_IMMERSION", "ACTIVE_FEEDBACK"],
     "저는 연구에 집중할 기회가 있었습니다. 매주 피드백을 받았습니다."),
    ("HIGH", "SUFFICIENT", "NORMAL", ["STRUCTURED_RESEARCH_GUIDANCE", "DIVERSE_RESEARCH_EXPERIENCE"],
     "처음에는 멘토링을 받았고 실험을 직접 했습니다. 논문을 읽고 발표를 했습니다."),
    ("MEDIUM", "SMALL_AMOUNT", "COOPERATIVE", ["STUDY_RESEARCH_BALANCE", "STRUCTURED_RESEARCH_GUIDANCE"],
     "저는 시험기간에 일정을 조정했다. 질문을 하면 답변을 들었습니다."),
    ("MEDIUM", "SMALL_AMOUNT", "COOPERATIVE", ["ACTIVE_FEEDBACK", "PROJECT_OPPORTUNITY"],
     "교수님께 피드백을 받았습니다. 팀원과 함께 프로젝트에 참여했습니다."),
    ("MEDIUM", "SMALL_AMOUNT", "COOPERATIVE", ["STUDY_RESEARCH_BALANCE", "PROJECT_OPPORTUNITY"],
     "저는 학업과 연구를 병행할 기회가 있었습니다. 프로젝트에 참여했습니다."),
    ("HIGH", "SUFFICIENT", "COMPETITIVE", ["RESEARCH_IMMERSION", "PROJECT_OPPORTUNITY"],
     "연구실에서 실험에 참여했습니다. 실험 시간이 부족했다."),
    ("HIGH", "SUFFICIENT", "NORMAL", ["RESEARCH_IMMERSION", "CAREER_CONNECTION"],
     "저는 연구에 집중할 기회가 있었습니다. 매주 논문을 읽고 발표를 했습니다."),
    ("HIGH", "SUFFICIENT", "COOPERATIVE", ["STRUCTURED_RESEARCH_GUIDANCE", "ACTIVE_FEEDBACK"],
     "처음에는 멘토링을 받았습니다. 교수님께 피드백을 받았습니다."),
    ("LOW", "NONE", "COOPERATIVE", ["STUDY_RESEARCH_BALANCE", "FREE_ATMOSPHERE"],
     "저는 시험기간에 일정을 조정했다. 분위기가 자유로웠다."),
    ("LOW", "SMALL_AMOUNT", "COOPERATIVE", ["PROFESSOR_COMMUNICATION", "STUDY_RESEARCH_BALANCE"],
     "질문을 하면 답변을 들었습니다. 학업과 연구를 병행할 기회가 있었습니다."),
]


def query(sql):
    result = subprocess.run(MYSQL, input=sql, text=True, encoding="utf-8", capture_output=True, check=True)
    return [line.split("\t") for line in result.stdout.splitlines()]


def literal(value):
    if isinstance(value, int):
        return str(value)
    return "0x" + value.encode("utf-8").hex()


def insert(table, columns, rows):
    values = ",\n".join("(" + ",".join(literal(value) for value in row) + ")" for row in rows)
    return f"INSERT INTO {table} ({columns}) VALUES {values} ON DUPLICATE KEY UPDATE id=id;"


def check_existing(table, key_column, expected):
    ids = ",".join(str(key) for key in expected)
    rows = query(f"SELECT id,{key_column} FROM {table} WHERE id IN ({ids});")
    for key, label in rows:
        if expected[int(key)] != label:
            raise RuntimeError(f"Existing {table} row {key} belongs to another dataset.")


def main():
    if query("SELECT DATABASE();") != [["sebu_ai_local"]]:
        raise RuntimeError("Only the dedicated sebu_ai_local database is supported.")
    inspect = subprocess.run(
        ["docker", "--context", "desktop-linux", "inspect", CONTAINER],
        text=True, encoding="utf-8", capture_output=True, check=True,
    )
    bindings = json.loads(inspect.stdout)[0]["HostConfig"]["PortBindings"]["3306/tcp"]
    if bindings != [{"HostIp": "127.0.0.1", "HostPort": "13306"}]:
        raise RuntimeError("Expected the isolated MySQL loopback port 13306.")
    fields = {str(field) for _, _, items, _ in LABS for field in items}
    available = {row[0] for row in query("SELECT id FROM research_field WHERE id IN (" + ",".join(fields) + ");")}
    if fields != available:
        raise RuntimeError("Load the research-field catalogue before adding the demo.")
    if query("SELECT id FROM department WHERE id=1;") != [["1"]]:
        raise RuntimeError("The local department catalogue is missing.")

    professors = [(lab_id, 1, f"시연용 교수 {index}") for index, (lab_id, _, _, _) in enumerate(LABS, 1)]
    users = [(72001 + index, f"chatdemo{index + 1}@example.invalid") for index in range(len(REVIEWS))]
    check_existing("professor", "name", {row[0]: row[2] for row in professors})
    check_existing("laboratory", "name", {row[0]: row[1] for row in LABS})
    check_existing("app_user", "email", dict(users))
    check_existing("laboratory_review", "laboratory_id",
                   {73001 + index: str(LABS[index // 2][0]) for index in range(len(REVIEWS))})

    statements = ["START TRANSACTION;"]
    statements.append(insert("professor", "id,department_id,name", professors))
    statements.append(insert("app_user", "id,email", users))
    statements.append(insert("laboratory", "id,professor_id,department_id,name,name_source,recruitment_status,description",
        [(lab_id, lab_id, 1, name, "OFFICIAL", "UNKNOWN", description) for lab_id, name, _, description in LABS]))
    links = [(lab_id, field) for lab_id, _, fields, _ in LABS for field in fields]
    values = ",".join(f"({lab},{field})" for lab, field in links)
    statements.append("INSERT INTO laboratory_research_field(laboratory_id,research_field_id) VALUES " + values +
                      " ON DUPLICATE KEY UPDATE laboratory_id=laboratory_id;")
    reviews = []
    tags = []
    for index, (intensity, compensation, atmosphere, selected_tags, content) in enumerate(REVIEWS):
        review_id = 73001 + index
        reviews.append((review_id, LABS[index // 2][0], users[index][0], "RESEARCH_ENVIRONMENT",
                        intensity, compensation, atmosphere, content, 2026, "SECOND_SEMESTER"))
        tags.extend((review_id, tag) for tag in selected_tags)
    statements.append(insert("laboratory_review",
        "id,laboratory_id,author_id,category,research_intensity,compensation,atmosphere,content,participation_year,participation_term",
        reviews))
    values = ",".join(f"({review},{literal(tag)})" for review, tag in tags)
    statements.append("INSERT INTO laboratory_review_tag(review_id,tag) VALUES " + values +
                      " ON DUPLICATE KEY UPDATE review_id=review_id;")
    statements.append("COMMIT;")
    query("\n".join(statements))
    counts = query("SELECT (SELECT COUNT(*) FROM laboratory WHERE id BETWEEN 71001 AND 71006), "
                   "(SELECT COUNT(*) FROM laboratory_review WHERE id BETWEEN 73001 AND 73012), "
                   "(SELECT COUNT(*) FROM laboratory_review_tag WHERE review_id BETWEEN 73001 AND 73012);")[0]
    print(json.dumps({"database": "sebu_ai_local", "fictionalLabs": int(counts[0]),
                      "fictionalReviews": int(counts[1]), "reviewTags": int(counts[2])}))


if __name__ == "__main__":
    main()
