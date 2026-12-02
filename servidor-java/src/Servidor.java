import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class Servidor {
    private static final int PORTA = 5000, MAX_CLIENTS = 3;
    private static final Map<Integer, Connection> conexoes = new HashMap<>();
    private static final Map<Integer, Integer> conversas = new HashMap<>();
    private static final Map<Integer, List<Mensagem>> caixas = new HashMap<>();
    private record Mensagem(int remetente, String texto) {}

    public static void main(String[] args) {
        try (ServerSocket servidor = new ServerSocket(PORTA)) {
            System.out.println("Servidor iniciado na porta " + PORTA + ". Máximo: " + MAX_CLIENTS);
            while (true) {
                Socket socket = servidor.accept();
                Connection c;
                synchronized (Servidor.class) {
                    if (conexoes.size() >= MAX_CLIENTS) {
                        socket.getOutputStream().write("FULL\n".getBytes(StandardCharsets.UTF_8)); socket.close(); continue;
                    }
                    int id = menorIdDisponivel();
                    c = new Connection(socket, id, () -> remover(id));
                    conexoes.put(id, c); caixas.put(id, new ArrayList<>());
                }
                c.iniciar(); c.enviar("CONNECTED"); c.enviar("ID|" + c.getId());
                System.out.println("Cliente #" + c.getId() + " conectado.");
            }
        } catch (IOException e) { System.out.println("Erro no servidor: " + e.getMessage()); }
    }

    // Chamado dentro do bloco synchronized da aceitação de novas conexões.
    private static int menorIdDisponivel() {
        int id = 1;
        while (conexoes.containsKey(id)) id++;
        return id;
    }

    static synchronized void processarComandoChat(Connection origem, String[] p) {
        int id = origem.getId();
        if (p.length == 2 && p[1].equals("LIST")) {
            StringJoiner ids = new StringJoiner(",");
            for (int outro : conexoes.keySet()) if (outro != id) ids.add(String.valueOf(outro));
            origem.enviar("CLIENTS|" + ids); return;
        }
        // Envio inicial não depende de aceitação. O servidor armazena a mensagem.
        if (p.length == 4 && p[1].equals("SEND")) {
            int destino = inteiro(p[2]); Connection c = conexoes.get(destino);
            if (c == null || destino == id) { origem.enviar("CHAT_ERROR|Destinatário inválido ou desconectado."); return; }
            String texto = p[3]; if (texto.isBlank()) { origem.enviar("CHAT_ERROR|Mensagem vazia."); return; }
            caixas.computeIfAbsent(destino, k -> new ArrayList<>()).add(new Mensagem(id, texto));
            c.enviar("CHAT_NOTICE|" + id);
            origem.enviar("CHAT_SENT|" + destino);
            System.out.println("[CAIXA] #" + id + " -> #" + destino + ": " + texto); return;
        }
        // Visualização é somente leitura: não cria conversa.
        if (p.length == 3 && p[1].equals("VIEW")) {
            int remetente = inteiro(p[2]); List<Mensagem> caixa = caixas.getOrDefault(id, List.of());
            boolean encontrou = false;
            for (Mensagem m : caixa) if (m.remetente() == remetente) { origem.enviar("CHAT_HISTORY|" + remetente + "|" + m.texto()); encontrou = true; }
            if (!encontrou) origem.enviar("CHAT_ERROR|Não há mensagens desse cliente para visualizar.");
            origem.enviar("CHAT_VIEW_END|" + remetente); return;
        }
        // A primeira resposta inicia a conversa e entrega a resposta ao remetente original.
        if (p.length == 4 && p[1].equals("REPLY")) {
            int remetente = inteiro(p[2]); Connection destino = conexoes.get(remetente);
            if (destino == null || !temMensagem(id, remetente)) { origem.enviar("CHAT_ERROR|Mensagem original não encontrada ou remetente desconectado."); return; }
            if (conversas.containsKey(id) || conversas.containsKey(remetente)) { origem.enviar("CHAT_ERROR|Um dos clientes já está em outra conversa."); return; }
            String texto = p[3]; if (texto.isBlank()) { origem.enviar("CHAT_ERROR|Resposta vazia."); return; }
            conversas.put(id, remetente); conversas.put(remetente, id);
            removerMensagens(id, remetente);
            origem.enviar("CHAT_STARTED|" + remetente); destino.enviar("CHAT_STARTED|" + id);
            destino.enviar("CHAT_MESSAGE|" + id + "|" + texto);
            System.out.println("Conversa iniciada: #" + remetente + " <-> #" + id); return;
        }
        if (p.length >= 3 && p[1].equals("MSG")) {
            Integer parceiro = conversas.get(id);
            if (parceiro == null) { origem.enviar("CHAT_ERROR|Conversa não estabelecida."); return; }
            Connection destino = conexoes.get(parceiro);
            if (destino == null) { encerrarConversa(id, "O outro cliente desconectou."); return; }
            destino.enviar("CHAT_MESSAGE|" + id + "|" + p[2]); return;
        }
        if (p.length == 2 && p[1].equals("X")) { encerrarConversa(id, "O cliente #" + id + " encerrou a conversa."); return; }
        origem.enviar("CHAT_ERROR|Comando 5 inválido.");
    }
    private static boolean temMensagem(int destino, int remetente) {
        return caixas.getOrDefault(destino, List.of()).stream().anyMatch(m -> m.remetente() == remetente);
    }
    private static void removerMensagens(int destino, int remetente) {
        List<Mensagem> l = caixas.get(destino); if (l != null) l.removeIf(m -> m.remetente() == remetente);
    }
    private static int inteiro(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return -1; } }
    private static void encerrarConversa(int id, String motivo) {
        Integer parceiro = conversas.remove(id);
        if (parceiro != null) { conversas.remove(parceiro); Connection a=conexoes.get(id), b=conexoes.get(parceiro); if(a!=null)a.enviar("CHAT_ENDED|"+motivo); if(b!=null)b.enviar("CHAT_ENDED|"+motivo); }
    }
    private static synchronized void remover(int id) {
        conexoes.remove(id);
        caixas.remove(id);
        // Evita que mensagens antigas sejam atribuídas a um novo cliente que reutilize este ID.
        for (List<Mensagem> caixa : caixas.values()) caixa.removeIf(m -> m.remetente() == id);
        encerrarConversa(id, "O outro cliente desconectou do servidor.");
        System.out.println("Cliente #"+id+" desconectado. Ativos: "+conexoes.size()+"/"+MAX_CLIENTS);
    }
}
