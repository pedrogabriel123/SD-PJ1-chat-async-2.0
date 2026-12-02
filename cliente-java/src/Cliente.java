import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Cliente {
    private static final String IP_SERVIDOR = "192.168.0.113";
    private static final int PORTA = 5000;
    private static final AtomicBoolean ativo = new AtomicBoolean(true);
    private static final AtomicInteger parceiro = new AtomicInteger(-1);
    private static final AtomicInteger ultimoRemetente = new AtomicInteger(-1);
    private static final AtomicBoolean aguardandoInicio = new AtomicBoolean(false);
    private static final BlockingQueue<String> eventos = new LinkedBlockingQueue<>();
    private static final BlockingQueue<String> entradas = new LinkedBlockingQueue<>();
    private static BufferedWriter saida;

    public static void main(String[] args) {
        try (Socket socket = new Socket(IP_SERVIDOR, PORTA);
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {

            saida = out;
            String status = in.readLine();
            if ("FULL".equals(status)) { System.out.println("Servidor cheio."); return; }
            if (!"CONNECTED".equals(status)) { System.out.println("Conexão não aceita: " + status); return; }
            System.out.println("Conectado! " + in.readLine());

            // Apenas esta thread lê o teclado. O fluxo principal decide se a entrada
            // pertence ao menu ou à conversa, considerando os eventos mais recentes.
            Thread leitorTeclado = new Thread(() -> {
                try (BufferedReader teclado = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    String linha;
                    while (ativo.get() && (linha = teclado.readLine()) != null) entradas.put(linha);
                } catch (Exception e) { if (ativo.get()) System.out.println("Leitura do teclado: " + e.getMessage()); }
                finally { ativo.set(false); }
            }, "leitor-teclado");
            leitorTeclado.setDaemon(true);
            leitorTeclado.start();

            Thread receptor = new Thread(() -> receber(in), "receptor-servidor");
            receptor.setDaemon(true);
            receptor.start();

            while (ativo.get()) {
                // Após enviar a resposta inicial, não aceite entradas do menu até o
                // servidor confirmar (ou rejeitar) a criação da conversa.
                if (aguardandoInicio.get()) {
                    String evento = eventos.poll(100, TimeUnit.MILLISECONDS);
                    if (evento != null) processarEvento(evento);
                    continue;
                }

                if (parceiro.get() > 0) {
                    String mensagem = lerEntrada("[Conversa com #" + parceiro.get() + "] Mensagem (X encerra): ");
                    if (mensagem == null) continue; // Um evento mudou o estado; reavaliar o modo.
                    enviar(mensagem.trim().equalsIgnoreCase("X") ? "5|X" : "5|MSG|" + mensagem);
                    continue;
                }

                System.out.println("\n1-Adição  2-Subtração  3-Multiplicação  4-Imagem  5-Mensagens/Chat  0-Sair  Y-Visualizar mensagem");
                String opcao = lerEntrada("Opção: ");
                if (opcao == null) continue;
                opcao = opcao.trim().toUpperCase(Locale.ROOT);

                switch (opcao) {
                    case "1": case "2": case "3": {
                        String a = lerEntrada("Número 1: "); if (a == null) break;
                        String b = lerEntrada("Número 2: "); if (b == null) break;
                        enviar(opcao + "|" + a.trim() + "|" + b.trim());
                        break;
                    }
                    case "4": enviar("4"); break;
                    case "5": {
                        enviar("5|LIST");
                        String lista = aguardarPrefixo("CLIENTS|");
                        if (lista == null) { System.out.println("Lista não recebida."); break; }
                        String ids = lista.substring("CLIENTS|".length());
                        if (ids.isBlank()) { System.out.println("Nenhum outro cliente conectado."); break; }
                        System.out.println("IDs disponíveis: " + ids);
                        String destino = lerEntrada("ID destinatário: "); if (destino == null) break;
                        String texto = lerEntrada("Mensagem inicial: "); if (texto == null) break;
                        enviar("5|SEND|" + destino.trim() + "|" + texto);
                        break;
                    }
                    case "Y": visualizarMensagem(); break;
                    case "0": {
                        enviar("0");
                        while (true) {
                            String evento = eventos.poll(100, TimeUnit.MILLISECONDS);
                            if (evento != null) {
                                if ("BYE".equals(evento)) {
                                    System.out.println("Servidor confirmou o encerramento da conexão.");
                                    break;
                                }
                                processarEvento(evento);
                            } else if (!ativo.get()) {
                                break;
                            }
                        }
                        ativo.set(false);
                        break;
                    }
                    default: System.out.println("Opção inválida.");
                }
            }
        } catch (Exception e) {
            if (ativo.get()) System.out.println("Erro: " + e.getMessage());
        } finally { ativo.set(false); }
    }

    // Espera uma entrada, mas continua processando eventos de rede. Se a conversa
    // começar/terminar enquanto o menu aguarda, interrompe o prompt atual.
    private static String lerEntrada(String prompt) throws InterruptedException {
        System.out.print(prompt);
        while (ativo.get()) {
            String evento = eventos.poll(80, TimeUnit.MILLISECONDS);
            if (evento != null) {
                if (processarEvento(evento)) return null;
                continue;
            }
            String linha = entradas.poll();
            if (linha != null) return linha;
        }
        return null;
    }

    // Retorna true quando houve transição de estado que exige sair do prompt atual.
    private static boolean processarEvento(String evento) {
        if (evento.startsWith("CHAT_NOTICE|")) {
            int id = parseId(evento.substring("CHAT_NOTICE|".length()));
            ultimoRemetente.set(id);
            System.out.println("\nVocê recebeu mensagem do cliente #" + id + ". Escolha Y para visualizar.");
        } else if (evento.startsWith("CHAT_STARTED|")) {
            int id = parseId(evento.substring("CHAT_STARTED|".length()));
            parceiro.set(id);
            aguardandoInicio.set(false);
            System.out.println("\nConversa permanente estabelecida com #" + id + ".");
            return true;
        } else if (evento.startsWith("CHAT_MESSAGE|")) {
            String[] p = evento.split("\\|", 3);
            if (p.length == 3) System.out.println("\n[Cliente #" + p[1] + "]: " + p[2]);
        } else if (evento.startsWith("CHAT_ENDED|")) {
            parceiro.set(-1);
            System.out.println("\nConversa encerrada: " + evento.substring("CHAT_ENDED|".length()));
            return true;
        } else if (evento.startsWith("RESULT|")) {
            System.out.println("Resultado: " + evento.substring(7));
        } else if (evento.startsWith("ERROR|") || evento.startsWith("CHAT_ERROR|")) {
            aguardandoInicio.set(false);
            System.out.println("Erro: " + evento.substring(evento.indexOf('|') + 1));
        } else if (evento.startsWith("CHAT_SENT|")) {
            System.out.println("Mensagem enviada ao cliente #" + evento.substring("CHAT_SENT|".length()) + ".");
        } else if (evento.startsWith("SERVER_TEXT|")) {
            System.out.println(evento.substring("SERVER_TEXT|".length()));
        } else {
            System.out.println("Servidor: " + evento);
        }
        return false;
    }

    private static String aguardarPrefixo(String prefixo) throws InterruptedException {
        while (ativo.get()) {
            String evento = eventos.poll(100, TimeUnit.MILLISECONDS);
            if (evento == null) continue;
            if (evento.startsWith(prefixo)) return evento;
            processarEvento(evento);
        }
        return null;
    }

    private static void visualizarMensagem() throws Exception {
        int remetente = ultimoRemetente.get();
        if (remetente < 0) { System.out.println("Nenhuma notificação pendente."); return; }
        enviar("5|VIEW|" + remetente);
        boolean encontrou = false;
        while (ativo.get()) {
            String evento = eventos.poll(5, TimeUnit.SECONDS);
            if (evento == null) { System.out.println("Tempo esgotado aguardando mensagens."); return; }
            if (evento.startsWith("CHAT_HISTORY|")) {
                String[] p = evento.split("\\|", 3);
                if (p.length == 3) { System.out.println("Mensagem recebida do cliente #" + p[1] + ": " + p[2]); encontrou = true; }
            } else if (evento.startsWith("CHAT_VIEW_END|")) {
                break;
            } else {
                processarEvento(evento);
                if (parceiro.get() > 0) return;
            }
        }
        if (!encontrou) { System.out.println("Não há mensagens novas desse cliente."); return; }
        String resposta = lerEntrada("Deseja responder e iniciar uma conversa permanente? (R/N): ");
        if (resposta == null) return;
        if (resposta.trim().equalsIgnoreCase("R")) {
            String texto = lerEntrada("Sua resposta: ");
            if (texto != null) {
                aguardandoInicio.set(true);
                enviar("5|REPLY|" + remetente + "|" + texto);
            }
        } else {
            System.out.println("Mensagem apenas visualizada; nenhuma conversa foi estabelecida.");
        }
    }

    private static int parseId(String valor) {
        try { return Integer.parseInt(valor.trim()); } catch (NumberFormatException e) { return -1; }
    }

    private static synchronized void enviar(String mensagem) throws IOException {
        saida.write(mensagem); saida.newLine(); saida.flush();
    }

    private static void receber(BufferedReader in) {
        try {
            String linha;
            while (ativo.get() && (linha = in.readLine()) != null) {
                if (linha.equals("BYE")) { eventos.offer("BYE"); ativo.set(false); break; }
                if (linha.startsWith("IMAGE|")) { receberImagem(in, linha); continue; }
                eventos.offer(linha);
            }
        } catch (Exception e) {
            if (ativo.get()) eventos.offer("SERVER_TEXT|Conexão interrompida: " + e.getMessage());
        } finally { ativo.set(false); }
    }

    private static void receberImagem(BufferedReader in, String cabecalho) throws IOException {
        int tamanho = Integer.parseInt(cabecalho.substring("IMAGE|".length()));
        String base64 = in.readLine();
        if (base64 == null || base64.length() != tamanho) throw new IOException("Imagem incompleta.");
        Path destino = Path.of("cliente-java/imagem_recebida.png");
        Files.write(destino, Base64.getDecoder().decode(base64));
        eventos.offer("SERVER_TEXT|Imagem salva em: " + destino.toAbsolutePath());
    }
}
