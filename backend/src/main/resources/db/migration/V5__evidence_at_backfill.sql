-- V3 전에 생긴 결정의 기준 시각을 근거 메시지에서 채운다(비어 있으면 처음 한 번은 아무 근거로나 값이 바뀜)
update decision d set evidence_at = (
    select max(m.at) from decision_evidence e join message m on m.id = e.message_id where e.decision_id = d.id
) where evidence_at is null;
