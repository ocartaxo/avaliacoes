CREATE TABLE avaliacoes_pendentes (
    id BIGSERIAL PRIMARY KEY NOT NULL,
    pedido_id BIGINT NOT NULL UNIQUE,
    pagamento_id BIGINT NOT NULL,
    nome_cliente VARCHAR(169) NOT NULL,
    valor_pagamento DECIMAL(19, 2) NOT NULL,
    status VARCHAR(32) NOT NULL,
    criado_em TIMESTAMP NOT NULL
);

CREATE TABLE processed_events (
    event_id UUID PRIMARY KEY NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    consumer_name VARCHAR(64) NOT NULL,
    processed_at TIMESTAMP NOT NULL
);
