package DX3.demo;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;



@Controller
public class IngestaController {

    @GetMapping("/")
    public String index() {
        return "index";
    }

    @PostMapping("/procesar-matriz")
    public String procesarMatriz(@RequestParam("archivo") MultipartFile archivo, Model model, RedirectAttributes redirectAttributes) {
        if (archivo.isEmpty()) {
            redirectAttributes.addFlashAttribute("mensaje", "ALERTA: La matriz poblacional está vacía o corrupta.");
            return "redirect:/";
        }

        String nombreArchivo = archivo.getOriginalFilename();
        boolean esCSV = nombreArchivo != null && nombreArchivo.toLowerCase().endsWith(".csv");
        
        List<Map<String, String>> sabanaMemoriaCruda = new ArrayList<>();
        String razonSocialCliente = "IDENTIDAD_NO_ENCONTRADA";

        try (InputStream is = archivo.getInputStream()) {

            // ==========================================
            // BIFURCACIÓN DE MOTORES DE INGESTA
            // ==========================================
            if (esCSV) {
                sabanaMemoriaCruda = extraerDatosDesdeCSV(is);
            } else {
                ZipSecureFile.setMinInflateRatio(0.0001); // Desbloqueo de seguridad para .xlsx
                sabanaMemoriaCruda = extraerDatosDesdeExcel(is);
            }

            if (sabanaMemoriaCruda.isEmpty()) {
                redirectAttributes.addFlashAttribute("mensaje", "ERROR ESTRUCTURAL: No se pudieron extraer datos del archivo.");
                return "redirect:/";
            }

            // ==========================================
            // APLICACIÓN DE FILTROS Y LEYES SST
            // ==========================================
            List<Map<String, String>> sabanaAuditada = new ArrayList<>();
            List<String> cabeceras = new ArrayList<>(sabanaMemoriaCruda.get(0).keySet());

            for (int i = 0; i < sabanaMemoriaCruda.size(); i++) {
                Map<String, String> registroCrudo = sabanaMemoriaCruda.get(i);
                Map<String, String> registroLimpio = new LinkedHashMap<>();

                for (Map.Entry<String, String> entry : registroCrudo.entrySet()) {
                    String nombreColumna = entry.getKey();
                    String valorCelda = entry.getValue();

                    // FILTRO 1: Limpieza aséptica
                    if (valorCelda.equalsIgnoreCase("N/A") || valorCelda.equalsIgnoreCase("NULL") || valorCelda.equals("-")) {
                        valorCelda = "";
                    }
                    registroLimpio.put(nombreColumna, valorCelda);
                }

                // FILTRO 2: Cerrojo Logístico
                String cargo = buscarValorIgnorandoCaso(registroLimpio, "cargo").toLowerCase();
                if (cargo.contains("coordinador") || cargo.contains("planeacion") || cargo.contains("ruta")) {
                    for (Map.Entry<String, String> entry : registroLimpio.entrySet()) {
                        String col = entry.getKey().toLowerCase();
                        if (col.contains("anexo") || col.contains("conductor") || col.contains("crc")) {
                            registroLimpio.put(entry.getKey(), "NO APLICA (ROL LOGÍSTICO)");
                        }
                    }
                }

                // Auditoría de Identidad: Preservación desde la columna ED (Índice 133) en la Fila 1 física
                if (i == 0) { // i=0 corresponde a la primera fila de datos reales
                    if (cabeceras.size() > 133) {
                        String cabeceraED = cabeceras.get(133);
                        razonSocialCliente = registroCrudo.getOrDefault(cabeceraED, "IDENTIDAD_NO_ENCONTRADA");
                    }
                }

                sabanaAuditada.add(registroLimpio);
            }

            // Inyección al Motor Visual
            model.addAttribute("empresa", razonSocialCliente);
            model.addAttribute("totalRegistros", sabanaAuditada.size());
            model.addAttribute("perfiles", sabanaAuditada);
            model.addAttribute("cabeceras", cabeceras);

            return "visor-auditoria";

        } catch (Exception e) {
            e.printStackTrace();
            redirectAttributes.addFlashAttribute("mensaje", "FALLO DE INGESTA TÉCNICA: " + e.getMessage());
            return "redirect:/";
        }
    }

    // ==========================================
   // ==========================================
    // MOTOR NATIVO CSV (Autómata Finito para Saltos de Línea Internos)
    // ==========================================
    private List<Map<String, String>> extraerDatosDesdeCSV(InputStream is) throws Exception {
        List<Map<String, String>> memoria = new ArrayList<>();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        
        List<List<String>> filasCSV = new ArrayList<>();
        List<String> filaActual = new ArrayList<>();
        StringBuilder campoActual = new StringBuilder();
        
        boolean enComillas = false;
        char delimitador = ','; // Operamos bajo el estándar de su captura visual
        
        int caracter;
        while ((caracter = br.read()) != -1) {
            char c = (char) caracter;
            
            if (enComillas) {
                if (c == '"') {
                    // Peek: Verificar si es una comilla escapada ("") o el cierre de la celda
                    br.mark(1);
                    int sig = br.read();
                    if (sig == '"') {
                        campoActual.append('"');
                    } else {
                        enComillas = false;
                        if (sig != -1) br.reset();
                    }
                } else {
                    campoActual.append(c); // Absorbe saltos de línea sin romper la matriz
                }
            } else {
                if (c == '"') {
                    enComillas = true;
                } else if (c == delimitador || c == ';') {
                    // Captura adaptativa del delimitador en la primera línea
                    if (filasCSV.isEmpty() && filaActual.isEmpty() && c == ';') delimitador = ';';
                    
                    if (c == delimitador) {
                        filaActual.add(limpiarCampoCSV(campoActual.toString()));
                        campoActual.setLength(0);
                    } else {
                        campoActual.append(c);
                    }
                } else if (c == '\r') {
                    // Ignorar Carriage Return fuera de comillas
                } else if (c == '\n') {
                    // Cierre real de fila
                    filaActual.add(limpiarCampoCSV(campoActual.toString()));
                    filasCSV.add(filaActual);
                    filaActual = new ArrayList<>();
                    campoActual.setLength(0);
                } else {
                    campoActual.append(c);
                }
            }
        }
        
        // Ingesta del remanente si no hay salto de línea final
        if (campoActual.length() > 0 || !filaActual.isEmpty()) {
            filaActual.add(limpiarCampoCSV(campoActual.toString()));
            filasCSV.add(filaActual);
        }

        if (filasCSV.isEmpty()) return memoria;

        // ==========================================
        // AUDITORÍA DE CABECERA (Mitigación de filas basura)
        // ==========================================
        // El sistema escanea hasta encontrar la verdadera cabecera (más de 15 columnas médicas)
        int indexCabecera = 0;
        for (int i = 0; i < filasCSV.size(); i++) {
            if (filasCSV.get(i).size() > 15) { 
                indexCabecera = i;
                break;
            }
        }
        
        List<String> cabeceras = filasCSV.get(indexCabecera);

        // ==========================================
        // ENSAMBLAJE DE MEMORIA
        // ==========================================
        for (int i = indexCabecera + 1; i < filasCSV.size(); i++) {
            List<String> valores = filasCSV.get(i);
            
            // Omitir filas en blanco o fantasmas
            if (valores.isEmpty() || (valores.size() == 1 && valores.get(0).isEmpty())) continue; 
            
            Map<String, String> registro = new LinkedHashMap<>();
            for (int j = 0; j < cabeceras.size(); j++) {
                String nombreColumna = cabeceras.get(j);
                String valor = (j < valores.size()) ? valores.get(j) : "";
                registro.put(nombreColumna, valor);
            }
            memoria.add(registro);
        }
        
        return memoria;
    }

    private String limpiarCampoCSV(String valor) {
        if (valor == null) return "";
        // Destrucción de caracteres ASCII invisibles conservando la ortografía
        return valor.replace(String.valueOf((char) 160), " ").trim();
    }

    // ==========================================
    // MOTOR EXCEL (Apache POI)
    // ==========================================
    private List<Map<String, String>> extraerDatosDesdeExcel(InputStream is) throws Exception {
        List<Map<String, String>> memoria = new ArrayList<>();
        try (Workbook workbook = new XSSFWorkbook(is)) {
            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter dataFormatter = new DataFormatter();
            Row cabecera = sheet.getRow(0);

            if (cabecera == null) return memoria;

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row fila = sheet.getRow(i);
                if (fila == null) continue;

                Map<String, String> registro = new LinkedHashMap<>();
                for (int j = 0; j < cabecera.getLastCellNum(); j++) {
                    String nombreColumna = dataFormatter.formatCellValue(cabecera.getCell(j)).trim();
                    String valorCelda = dataFormatter.formatCellValue(fila.getCell(j)).trim();
                    registro.put(nombreColumna, valorCelda);
                }
                memoria.add(registro);
            }
        }
        return memoria;
    }

    // Utilidad de extracción segura
    private String buscarValorIgnorandoCaso(Map<String, String> mapa, String claveBuscada) {
        for (Map.Entry<String, String> entry : mapa.entrySet()) {
            if (entry.getKey().toLowerCase().contains(claveBuscada.toLowerCase())) {
                return entry.getValue();
            }
        }
        return "";
    }

    // ==========================================
    // MÓDULO DE PRUEBA: CONEXIÓN API NVIDIA LLM
    // ==========================================
    @PostMapping("/api/test-nvidia")
    @ResponseBody
    public ResponseEntity<String> testNvidiaApi(@RequestBody Map<String, String> payload) {
        String pregunta = payload.getOrDefault("pregunta", "").replace("\"", "\\\"");
        String apiKey = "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";
        String url = "https://integrate.api.nvidia.com/v1/chat/completions";

        // Inyección del modelo meta/llama-3.1-8b-instruct en el cuerpo JSON
        String jsonBody = "{\n" +
                "  \"model\": \"meta/llama-3.1-8b-instruct\",\n" +
                "  \"messages\": [{\"role\": \"user\", \"content\": \"" + pregunta + "\"}],\n" +
                "  \"max_tokens\": 1024\n" +
                "}";

        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return ResponseEntity.status(response.statusCode()).body(response.body());
        } catch (Exception e) {
            return ResponseEntity.status(500).body("{\"error\": \"Fallo de túnel HTTP: " + e.getMessage() + "\"}");
        }
    }
}