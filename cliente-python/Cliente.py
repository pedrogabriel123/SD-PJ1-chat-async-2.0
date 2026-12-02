import base64
import queue
import select
import socket
import sys
import threading
import time
from pathlib import Path

IP_SERVIDOR = "192.168.0.113"
PORTA = 5000

ativo = threading.Event()
ativo.set()
eventos = queue.Queue()
lock_saida = threading.Lock()
parceiro = -1
ultimo_remetente = -1
aguardando_inicio = False
saida = None


def enviar(msg):
    with lock_saida:
        saida.write(msg + "\n")
        saida.flush()


def receber_imagem(entrada, cabecalho):
    tamanho = int(cabecalho.split("|", 1)[1])
    conteudo = entrada.readline().rstrip("\n")
    if len(conteudo) != tamanho:
        raise ConnectionError("Imagem incompleta")
    destino = Path(__file__).resolve().parent / "imagem_recebida.png"
    destino.write_bytes(base64.b64decode(conteudo, validate=True))
    eventos.put("SERVER_TEXT|Imagem salva em: " + str(destino))


def receptor(entrada):
    try:
        for linha in entrada:
            r = linha.rstrip("\r\n")
            if r == "BYE":
                eventos.put("BYE")
                ativo.clear()
                break
            if r.startswith("IMAGE|"):
                receber_imagem(entrada, r)
            else:
                # O receptor não altera o estado da interface: apenas encaminha eventos.
                eventos.put(r)
    except (OSError, ValueError, ConnectionError) as e:
        if ativo.is_set():
            eventos.put("SERVER_TEXT|Erro na recepção: " + str(e))
    finally:
        ativo.clear()


def processar_evento(evento):
    """Processa eventos de rede no fluxo principal e retorna se houve troca de modo."""
    global parceiro, ultimo_remetente, aguardando_inicio

    if evento.startswith("CHAT_NOTICE|"):
        try:
            ultimo_remetente = int(evento.split("|", 1)[1])
        except ValueError:
            ultimo_remetente = -1
        print(f"\nVocê recebeu mensagem do cliente #{ultimo_remetente}. Escolha Y para visualizar.")
    elif evento.startswith("CHAT_STARTED|"):
        try:
            parceiro = int(evento.split("|", 1)[1])
        except ValueError:
            parceiro = -1
        aguardando_inicio = False
        print(f"\nConversa permanente estabelecida com #{parceiro}.")
        return True
    elif evento.startswith("CHAT_ENDED|"):
        parceiro = -1
        aguardando_inicio = False
        print("\nConversa encerrada:", evento.split("|", 1)[1])
        return True
    elif evento.startswith("CHAT_MESSAGE|"):
        p = evento.split("|", 2)
        if len(p) == 3:
            print(f"\n[Cliente #{p[1]}]: {p[2]}")
    elif evento.startswith("RESULT|"):
        print("Resultado:", evento[7:])
    elif evento.startswith(("ERROR|", "CHAT_ERROR|")):
        aguardando_inicio = False
        print("Erro:", evento.split("|", 1)[1])
    elif evento.startswith("CHAT_SENT|"):
        print("Mensagem enviada ao cliente #" + evento.split("|", 1)[1] + ".")
    elif evento.startswith("SERVER_TEXT|"):
        print(evento.split("|", 1)[1])
    elif evento.startswith("CLIENTS|",):
        # Respostas solicitadas são consumidas por aguardar_prefixo.
        pass
    elif evento.startswith(("CHAT_HISTORY|", "CHAT_VIEW_END|")):
        # Respostas de visualização são consumidas por visualizar_mensagem.
        pass
    else:
        print("Servidor:", evento)
    return False


def ler_entrada(prompt):
    """Lê stdin no próprio fluxo principal, sem thread bloqueada em input().

    select() permite intercalar a leitura do teclado com eventos de rede e,
    principalmente, sair imediatamente quando o servidor envia BYE/fecha o socket.
    """
    print(prompt, end="", flush=True)
    while ativo.is_set():
        try:
            evento = eventos.get_nowait()
        except queue.Empty:
            evento = None
        if evento is not None:
            if processar_evento(evento):
                return None
            continue

        try:
            pronto, _, _ = select.select([sys.stdin], [], [], 0.08)
        except (OSError, ValueError):
            ativo.clear()
            return None
        if pronto:
            linha = sys.stdin.readline()
            if linha == "":
                ativo.clear()
                return None
            return linha.rstrip("\r\n")
    return None


def aguardar_prefixo(prefixo, timeout=5):
    fim = time.monotonic() + timeout
    while ativo.is_set() and time.monotonic() < fim:
        try:
            evento = eventos.get(timeout=0.1)
        except queue.Empty:
            continue
        if evento.startswith(prefixo):
            return evento
        processar_evento(evento)
    return None


def visualizar_mensagem():
    global aguardando_inicio
    if ultimo_remetente < 0:
        print("Nenhuma notificação pendente.")
        return

    remetente = ultimo_remetente
    enviar(f"5|VIEW|{remetente}")
    encontrou = False
    fim = time.monotonic() + 5
    while ativo.is_set() and time.monotonic() < fim:
        try:
            evento = eventos.get(timeout=0.1)
        except queue.Empty:
            continue
        if evento.startswith("CHAT_HISTORY|"):
            partes = evento.split("|", 2)
            if len(partes) == 3:
                print(f"Mensagem recebida do cliente #{partes[1]}: {partes[2]}")
                encontrou = True
        elif evento.startswith("CHAT_VIEW_END|"):
            break
        else:
            if processar_evento(evento) and parceiro > 0:
                return

    if not encontrou:
        print("Não há mensagens novas desse cliente ou o tempo de espera terminou.")
        return

    resposta = ler_entrada("Deseja responder e iniciar uma conversa permanente? (R/N): ")
    if resposta is None:
        return
    if resposta.strip().upper() == "R":
        texto = ler_entrada("Sua resposta: ")
        if texto is not None:
            # Bloqueia o menu até a confirmação do servidor.
            aguardando_inicio = True
            enviar(f"5|REPLY|{remetente}|{texto}")
    else:
        print("Mensagem apenas visualizada; nenhuma conversa foi estabelecida.")


def executar_cliente():
    global saida, parceiro
    try:
        cliente = socket.create_connection((IP_SERVIDOR, PORTA))
    except OSError as e:
        print("Erro ao conectar:", e)
        return

    with cliente:
        entrada = cliente.makefile("r", encoding="utf-8", newline="\n")
        saida = cliente.makefile("w", encoding="utf-8", newline="\n")
        status = entrada.readline().rstrip("\n")
        if status == "FULL":
            print("Servidor cheio.")
            return
        if status != "CONNECTED":
            print("Conexão não aceita:", status)
            return
        identificacao = entrada.readline().rstrip("\n")
        print("Conectado ao servidor!", identificacao)

        threading.Thread(target=receptor, args=(entrada,), daemon=True).start()

        while ativo.is_set():
            # Não consome entrada do usuário até receber a confirmação do REPLY.
            if aguardando_inicio:
                try:
                    evento = eventos.get(timeout=0.1)
                    processar_evento(evento)
                except queue.Empty:
                    pass
                continue

            if parceiro > 0:
                msg = ler_entrada(f"[Conversa com #{parceiro}] Mensagem (X encerra): ")
                if msg is None:
                    continue
                enviar("5|X" if msg.strip().upper() == "X" else "5|MSG|" + msg)
                continue

            print("\n1-Adição  2-Subtração  3-Multiplicação  4-Imagem  5-Mensagens/Chat  0-Sair  Y-Visualizar mensagem")
            op = ler_entrada("Opção: ")
            if op is None:
                continue
            op = op.strip().upper()

            if op in ("1", "2", "3"):
                a = ler_entrada("Número 1: ")
                if a is None: continue
                b = ler_entrada("Número 2: ")
                if b is None: continue
                enviar(f"{op}|{a.strip()}|{b.strip()}")
            elif op == "4":
                enviar("4")
            elif op == "5":
                enviar("5|LIST")
                lista = aguardar_prefixo("CLIENTS|")
                if lista is None:
                    print("Lista não recebida.")
                    continue
                ids = lista.split("|", 1)[1]
                if not ids:
                    print("Nenhum outro cliente conectado.")
                    continue
                print("IDs disponíveis:", ids)
                destino = ler_entrada("ID destinatário: ")
                if destino is None: continue
                texto = ler_entrada("Mensagem inicial: ")
                if texto is not None:
                    enviar(f"5|SEND|{destino.strip()}|{texto}")
            elif op == "Y":
                visualizar_mensagem()
            elif op == "0":
                # Aguarda o BYE do servidor antes de fechar o socket e sair.
                enviar("0")
                while True:
                    try:
                        evento = eventos.get(timeout=0.1)
                    except queue.Empty:
                        if not ativo.is_set():
                            break
                        continue
                    if evento == "BYE":
                        print("Servidor confirmou o encerramento da conexão.")
                        break
                    processar_evento(evento)
                break
            else:
                print("Opção inválida.")

        try:
            saida.close()
            entrada.close()
        except OSError:
            pass


if __name__ == "__main__":
    executar_cliente()
