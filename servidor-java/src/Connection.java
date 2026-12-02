import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import java.util.concurrent.*;

public class Connection {
    private final Socket socket;
    private final int id;
    private final BufferedReader entrada;
    private final BufferedWriter saida;
    private final BlockingQueue<String> filaSaida = new ArrayBlockingQueue<>(100);
    private final Object lockSaida = new Object();
    private final Runnable aoEncerrar;
    private Thread leitura, escrita;
    private volatile boolean encerrada = false, encerramentoGracioso = false;

    public Connection(Socket socket, int id, Runnable aoEncerrar) throws IOException {
        this.socket = socket; this.id = id; this.aoEncerrar = aoEncerrar;
        entrada = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        saida = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    }
    public int getId() { return id; }
    public void iniciar() {
        escrita = new Thread(this::executarEscrita, "escrita-" + id);
        leitura = new Thread(this::executarLeitura, "leitura-" + id);
        escrita.start(); leitura.start();
    }
    private void executarLeitura() {
        try {
            String linha;
            while (!encerrada && (linha = entrada.readLine()) != null) {
                System.out.println("Recebido do cliente #" + id + ": " + linha);
                processar(linha);
                if (encerramentoGracioso) break;
            }
        } catch (IOException e) { if (!encerrada) System.out.println("Leitura #" + id + ": " + e.getMessage()); }
        finally { if (!encerramentoGracioso) encerrar(); }
    }
    private void processar(String linha) {
        String[] p = linha.split("\\|", 4);
        switch (p[0]) {
            case "0": if (p.length == 1) solicitarEncerramento(); else enviar("ERROR|Comando 0 inválido"); break;
            case "1": case "2": case "3": operacao(p); break;
            case "4": if (p.length == 1) enviarImagem(); else enviar("ERROR|Comando 4 inválido"); break;
            case "5": Servidor.processarComandoChat(this, p); break;
            default: enviar("ERROR|Comando desconhecido");
        }
    }
    private void operacao(String[] p) {
        if (p.length != 3) { enviar("ERROR|Use comando|numero1|numero2"); return; }
        try {
            double a = Double.parseDouble(p[1]), b = Double.parseDouble(p[2]), r;
            switch (p[0]) { case "1": r=a+b; break; case "2": r=a-b; break; default: r=a*b; }
            if (!Double.isFinite(r)) enviar("ERROR|Resultado fora do limite numérico"); else enviar("RESULT|" + r);
        } catch (NumberFormatException e) { enviar("ERROR|Operandos inválidos"); }
    }
    private void enviarImagem() {
        try {
            Path[] caminhos = { Path.of("servidor-java", "imagens", "imagem.png"), Path.of("imagens", "imagem.png"), Path.of("..", "imagens", "imagem.png") };
            Path arquivo = null;
            for (Path p : caminhos) if (Files.isRegularFile(p)) { arquivo=p; break; }
            if (arquivo == null) { enviar("ERROR|Arquivo imagem.png não encontrado"); return; }
            byte[] bytes = Files.readAllBytes(arquivo);
            String base64 = Base64.getEncoder().encodeToString(bytes);
            enviarEmSequencia("IMAGE|" + base64.length(), base64);
        } catch (IOException e) { enviar("ERROR|Falha ao ler a imagem"); }
    }
    private void executarEscrita() {
        try {
            while (true) {
                String m = filaSaida.take(); saida.write(m); saida.newLine(); saida.flush();
                if (encerramentoGracioso && m.equals("BYE")) break;
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (IOException e) { if (!encerrada) System.out.println("Escrita #" + id + ": " + e.getMessage()); }
        finally { encerrar(); }
    }
    public void enviar(String m) { enviarEmSequencia(m); }
    private void enviarEmSequencia(String... mensagens) {
        synchronized (lockSaida) {
            if (encerrada || encerramentoGracioso) return;
            try { for (String m : mensagens) filaSaida.put(m); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); encerrar(); }
        }
    }
    private void solicitarEncerramento() {
        synchronized (lockSaida) {
            if (encerrada || encerramentoGracioso) return;
            encerramentoGracioso = true;
            try { filaSaida.put("BYE"); } catch (InterruptedException e) { Thread.currentThread().interrupt(); encerrar(); }
        }
    }
    public void encerrar() {
        synchronized (this) { if (encerrada) return; encerrada=true; }
        try { socket.close(); } catch (IOException ignored) { }
        if (leitura != null && leitura != Thread.currentThread()) leitura.interrupt();
        if (escrita != null && escrita != Thread.currentThread()) escrita.interrupt();
        aoEncerrar.run();
    }
}
