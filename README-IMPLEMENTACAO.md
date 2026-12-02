# SD-PJ1 – Mensagens assíncronas e conversa sob demanda

## Alterações desta versão

- Ao escolher `0`, o cliente Python aguarda a confirmação `BYE` do servidor antes de encerrar o socket e finalizar. A leitura do teclado é feita no próprio fluxo principal com `select`, sem uma thread daemon presa em `input()`. Assim, o processo termina imediatamente após o `BYE`, sem exigir uma segunda tecla ou tentativa de envio.
- O servidor reutiliza o menor ID positivo disponível. Por exemplo, se os clientes `1` e `3` estiverem conectados e o `2` for liberado, a próxima conexão recebe o ID `2`.
- Ao desconectar um cliente, o servidor também remove das caixas postais as mensagens cujo remetente era aquele ID, evitando que mensagens antigas sejam associadas a um novo cliente após a reutilização do identificador.


A mensagem inicial não depende de convite ou aceitação. O servidor mantém uma caixa postal por cliente, armazena a mensagem e notifica o destinatário. Visualizar uma mensagem é uma operação somente de leitura e **não** estabelece conversa.

A conversa permanente começa somente quando o destinatário envia uma resposta. Nesse momento, o servidor associa os dois IDs, avisa ambos e encaminha a resposta. Durante a conversa, `5|MSG|texto` envia mensagens continuamente; `5|X` encerra a conversa para os dois, sem encerrar as conexões com o servidor.

## Protocolo do comando 5

- `5|LIST`: lista os outros clientes conectados.
- `5|SEND|ID|texto`: envia e armazena uma mensagem inicial sem aguardar aceitação.
- `5|VIEW|ID`: visualiza as mensagens pendentes daquele remetente, sem abrir conversa.
- `5|REPLY|ID|texto`: responde a uma mensagem pendente e inicia a conversa permanente.
- `5|MSG|texto`: envia mensagem dentro de uma conversa já estabelecida.
- `5|X`: encerra a conversa atual.

Os comandos `0` a `4` permanecem destinados ao servidor, como na versão original. O comando `0` encerra a conexão com confirmação do servidor (`BYE`); `5|X` encerra apenas a conversa.

## Uso dos clientes

1. Escolha `5`, selecione o ID e escreva a mensagem inicial.
2. O destinatário recebe uma notificação assíncrona. No menu, digita `Y` (ou `y`) para visualizar.
3. Após visualizar, escolhe `R` para responder ou `N` para apenas retornar ao menu.
4. Se responder, a conversa permanente é iniciada automaticamente. O cliente muda para o modo de conversa e qualquer texto digitado é enviado ao parceiro. Digite `X` para encerrá-la.

Nos clientes, a leitura do teclado e o processamento dos eventos de rede são coordenados para evitar bloqueios e entradas consumidas no modo errado. No cliente Python em Linux, `select` permite interromper a espera por entrada quando o servidor encerra a conexão. No cliente Java, somente uma thread lê o teclado. O fluxo principal processa os eventos recebidos do servidor antes de interpretar a próxima entrada, evitando que uma mensagem digitada após o início da conversa seja consumida como opção do menu.

## Configuração

Ajuste `IP_SERVIDOR` no cliente Python e `IP_SERVIDOR` no cliente Java conforme o endereço do servidor. A imagem `servidor-java/imagens/imagem.png` deve ser mantida no projeto original para a operação 4.

## Compilação Java

Na raiz do projeto:

```bash
mkdir -p build
javac -encoding UTF-8 -d build servidor-java/src/Servidor.java servidor-java/src/Connection.java cliente-java/src/Cliente.java
```

Execute o servidor:

```bash
java -cp build Servidor
```

Em outro terminal, execute o cliente Java:

```bash
java -cp build Cliente
```

Execute o cliente Python:

```bash
python3 cliente-python/Cliente.py
```

## Observações

- O servidor é o único intermediário das mensagens entre clientes. Não há socket direto cliente-cliente.
- As mensagens pendentes são mantidas em memória no servidor e removidas quando o destinatário responde; não são persistidas em disco.
- O limite de clientes permanece configurado em `MAX_CLIENTS` no servidor.
