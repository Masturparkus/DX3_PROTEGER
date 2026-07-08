package DX3.demo;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Controller
@SessionAttributes({"resultadoAuditoria", "empresa", "cabeceras", "totalRegistros"})
public class IngestaController {

    @Autowired
    private AuditoriaSSTService auditoriaSSTService;

    @Autowired
    private PipelineValidacionCruzadaService pipelineValidacionCruzadaService;

    @GetMapping("/")
    public String index() {
        return "index";
    }

    @PostMapping("/procesar-matriz")
    public String procesarMatriz(@RequestParam("archivo") MultipartFile archivo, Model model, RedirectAttributes redirectAttributes) {
        if (archivo.isEmpty()) {
            redirectAttributes.addFlashAttribute("mensaje", "ALERTA: La matriz poblacional está vacía.");
            return "redirect:/";
        }

        String nombreArchivo = archivo.getOriginalFilename();
        boolean esCSV = nombreArchivo != null && nombreArchivo.toLowerCase().endsWith(".csv");

        List<Map<String, String>> sabanaMemoriaCruda = new ArrayList<>();
        List<String> cabeceras = new ArrayList<>();
        String razonSocialCliente = "IDENTIDAD_NO_ENCONTRADA";

        try (InputStream is = archivo.getInputStream()) {
            if (esCSV) {
                sabanaMemoriaCruda = extraerDatosDesdeCSV(is, cabeceras);
            } else {
                ZipSecureFile.setMinInflateRatio(0.0001);
                sabanaMemoriaCruda = extraerDatosDesdeExcel(is, cabeceras);
            }

            if (sabanaMemoriaCruda.isEmpty() || cabeceras.isEmpty()) {
                redirectAttributes.addFlashAttribute("mensaje", "ERROR ESTRUCTURAL: No se detectó estructura de datos.");
                return "redirect:/";
            }

            // AUDITORÍA DE IDENTIDAD INMUTABLE
            if (sabanaMemoriaCruda.size() > 0 && cabeceras.size() > 133) {
                String cabeceraED = cabeceras.get(133);
                razonSocialCliente = sabanaMemoriaCruda.get(0).getOrDefault(cabeceraED, "IDENTIDAD_NO_ENCONTRADA");
            }

            // MOTOR LEVENSHTEIN
            AuditoriaSSTService.ResultadoAuditoria resultado = auditoriaSSTService.auditar(sabanaMemoriaCruda, cabeceras);

            // MOTOR DE VALIDACIÓN CRUZADA
            pipelineValidacionCruzadaService.auditarCoherenciaClinica(resultado.filasCorregidas(), resultado.hallazgos());

            // CERROJO LOGÍSTICO
            List<Map<String, String>> filasFinales = resultado.filasCorregidas();
            for (Map<String, String> registro : filasFinales) {
                String cargo = buscarValorIgnorandoCaso(registro, "cargo").toLowerCase();
                if (cargo.contains("coordinador") || cargo.contains("planeacion") || cargo.contains("ruta")) {
                    for (Map.Entry<String, String> entry : registro.entrySet()) {
                        String col = entry.getKey().toLowerCase();
                        if (col.contains("anexo") || col.contains("conductor") || col.contains("crc")) {
                            registro.put(entry.getKey(), "NO APLICA (ROL LOGÍSTICO)");
                        }
                    }
                }
            }

            model.addAttribute("resultadoAuditoria", resultado);
            model.addAttribute("empresa", razonSocialCliente);
            model.addAttribute("cabeceras", cabeceras);
            model.addAttribute("totalRegistros", filasFinales.size());

            return "redirect:/revision-errores";

        } catch (Exception e) {
            e.printStackTrace();
            redirectAttributes.addFlashAttribute("mensaje", "FALLO TÉCNICO: " + e.getMessage());
            return "redirect:/";
        }
    }

    // ==========================================
    // RECOLECTOR DE RESOLUCIONES MANUALES
    // ==========================================
    @PostMapping("/aplicar-correcciones")
    public String aplicarCorrecciones(@RequestParam Map<String, String> parametros, Model model) {
        if (!model.containsAttribute("resultadoAuditoria")) return "redirect:/";
        
        AuditoriaSSTService.ResultadoAuditoria resultado = (AuditoriaSSTService.ResultadoAuditoria) model.getAttribute("resultadoAuditoria");
        List<Map<String, String>> filas = resultado.filasCorregidas();

        for (int i = 0; i < resultado.hallazgos().size(); i++) {
            String nuevoValor = parametros.get("correcciones[" + i + "].nuevoValor");
            if (nuevoValor != null && !nuevoValor.isEmpty()) {
                int filaReal = resultado.hallazgos().get(i).fila();
                String columna = resultado.hallazgos().get(i).columna();
                int indexMemoria = filaReal - 2; 
                if (indexMemoria >= 0 && indexMemoria < filas.size()) {
                    filas.get(indexMemoria).put(columna, nuevoValor);
                }
            }
        }
        return "redirect:/visor-opcional";
    }

    // ==========================================
    // VISTAS DE SESIÓN
    // ==========================================
    @GetMapping("/revision-errores")
    public String mostrarErrores(Model model) {
        if (!model.containsAttribute("resultadoAuditoria")) return "redirect:/";
        return "revision-errores";
    }

    @GetMapping("/visor-opcional")
    public String mostrarVisorCompleto(Model model) {
        if (!model.containsAttribute("resultadoAuditoria")) return "redirect:/";
        return "visor-auditoria";
    }

    // ==========================================
    // ALGORITMO DE DESAMBIGUACIÓN DE CABECERAS
    // ==========================================
    private String desambiguarCabecera(String nombreBase, List<String> cabecerasExistentes) {
        if (nombreBase.isEmpty()) {
            nombreBase = "COLUMNA_VACIA";
        }
        String nombreUnico = nombreBase;
        int contador = 2;
        while (cabecerasExistentes.contains(nombreUnico)) {
            nombreUnico = nombreBase + " (" + contador + ")";
            contador++;
        }
        return nombreUnico;
    }

// ==========================================
// PROTOCOLO DE ANIQUILACIÓN DE SESIÓN (KILL SWITCH)
// ==========================================
    @GetMapping("/cancelar-ingesta")
    public String cancelarIngesta(org.springframework.web.bind.support.SessionStatus status, jakarta.servlet.http.HttpSession session, RedirectAttributes redirectAttributes) {
        // 1. Destrucción del anclaje de @SessionAttributes
        status.setComplete();
        // 2. Invalidación absoluta del contexto HTTP
        session.invalidate();

        redirectAttributes.addFlashAttribute("mensaje", "OPERACIÓN ABORTADA: La matriz en memoria ha sido purgada exitosamente.");
        return "redirect:/";
    }


    // ==========================================
    // MOTORES DE EXTRACCIÓN (CSV y Excel)
    // ==========================================
    private List<Map<String, String>> extraerDatosDesdeCSV(InputStream is, List<String> cabecerasOut) throws Exception {
        List<Map<String, String>> memoria = new ArrayList<>();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        List<List<String>> filasCSV = new ArrayList<>();
        List<String> filaActual = new ArrayList<>();
        StringBuilder campoActual = new StringBuilder();
        boolean enComillas = false;
        char delimitador = ',';

        int caracter;
        while ((caracter = br.read()) != -1) {
            char c = (char) caracter;
            if (enComillas) {
                if (c == '"') {
                    br.mark(1);
                    int sig = br.read();
                    if (sig == '"') {
                        campoActual.append('"');
                    } else {
                        enComillas = false;
                        if (sig != -1) br.reset();
                    }
                } else {
                    campoActual.append(c);
                }
            } else {
                if (c == '"') {
                    enComillas = true;
                } else if (c == delimitador || c == ';') {
                    if (filasCSV.isEmpty() && filaActual.isEmpty() && c == ';') delimitador = ';';
                    if (c == delimitador) {
                        filaActual.add(limpiarCampo(campoActual.toString()));
                        campoActual.setLength(0);
                    } else {
                        campoActual.append(c);
                    }
                } else if (c == '\r') {
                } else if (c == '\n') {
                    filaActual.add(limpiarCampo(campoActual.toString()));
                    filasCSV.add(filaActual);
                    filaActual = new ArrayList<>();
                    campoActual.setLength(0);
                } else {
                    campoActual.append(c);
                }
            }
        }
        if (campoActual.length() > 0 || !filaActual.isEmpty()) {
            filaActual.add(limpiarCampo(campoActual.toString()));
            filasCSV.add(filaActual);
        }

        if (filasCSV.isEmpty()) return memoria;

        int indexCabecera = 0;
        for (int i = 0; i < filasCSV.size(); i++) {
            if (filasCSV.get(i).size() > 15) { 
                indexCabecera = i;
                break;
            }
        }

        for (String colCruda : filasCSV.get(indexCabecera)) {
            cabecerasOut.add(desambiguarCabecera(colCruda, cabecerasOut));
        }

        for (int i = indexCabecera + 1; i < filasCSV.size(); i++) {
            List<String> valores = filasCSV.get(i);
            if (valores.isEmpty() || (valores.size() == 1 && valores.get(0).isEmpty())) continue; 

            Map<String, String> registro = new LinkedHashMap<>();
            for (int j = 0; j < cabecerasOut.size(); j++) {
                String val = (j < valores.size()) ? valores.get(j) : "";
                registro.put(cabecerasOut.get(j), val);
            }
            memoria.add(registro);
        }
        return memoria;
    }

    private List<Map<String, String>> extraerDatosDesdeExcel(InputStream is, List<String> cabecerasOut) throws Exception {
        List<Map<String, String>> memoria = new ArrayList<>();
        DataFormatter dataFormatter = new DataFormatter();
        try (Workbook workbook = new XSSFWorkbook(is)) {
            Sheet sheet = workbook.getSheetAt(0);
            Row cabecera = sheet.getRow(0);
            if (cabecera == null) return memoria;

            for (int j = 0; j < cabecera.getLastCellNum(); j++) {
                String colLimpia = limpiarCampo(dataFormatter.formatCellValue(cabecera.getCell(j)));
                cabecerasOut.add(desambiguarCabecera(colLimpia, cabecerasOut));
            }

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row fila = sheet.getRow(i);
                if (fila == null) continue;

                Map<String, String> registro = new LinkedHashMap<>();
                for (int j = 0; j < cabecerasOut.size(); j++) {
                    Cell celda = fila.getCell(j);
                    String val = (celda != null) ? limpiarCampo(dataFormatter.formatCellValue(celda)) : "";
                    registro.put(cabecerasOut.get(j), val);
                }
                memoria.add(registro);
            }
        }
        return memoria;
    }

    private String limpiarCampo(String valor) {
        if (valor == null) return "";
        String temp = valor.replace(String.valueOf((char) 160), " ").trim();
        if (temp.equalsIgnoreCase("N/A") || temp.equalsIgnoreCase("NULL") || temp.equals("-")) return "";
        return temp;
    }

    private String buscarValorIgnorandoCaso(Map<String, String> mapa, String claveBuscada) {
        for (Map.Entry<String, String> entry : mapa.entrySet()) {
            if (entry.getKey().toLowerCase().contains(claveBuscada.toLowerCase())) return entry.getValue();
        }
        return "";
    }

    // ==========================================
    // MÓDULO API NVIDIA LLM
    // ==========================================
    @PostMapping("/api/test-nvidia")
    @ResponseBody
    public ResponseEntity<String> testNvidiaApi(@RequestBody Map<String, String> payload) {
        String pregunta = payload.getOrDefault("pregunta", "").replace("\"", "\\\"");
        String apiKey = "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";
        String url = "https://integrate.api.nvidia.com/v1/chat/completions";

        String jsonBody = "{\n  \"model\": \"meta/llama-3.1-8b-instruct\",\n  \"messages\": [{\"role\": \"user\", \"content\": \"" + pregunta + "\"}],\n  \"max_tokens\": 1024\n}";

        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody)).build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return ResponseEntity.status(response.statusCode()).body(response.body());
        } catch (Exception e) {
            return ResponseEntity.status(500).body("{\"error\": \"Fallo de túnel: " + e.getMessage() + "\"}");
        }
    }
}