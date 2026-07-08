package DX3.demo;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class PipelineValidacionCruzadaService {

    public void auditarCoherenciaClinica(List<Map<String, String>> matriz, List<AuditoriaSSTService.HallazgoAuditoria> hallazgosExistentes) {
        for (int i = 0; i < matriz.size(); i++) {
            Map<String, String> registro = matriz.get(i);
            int filaFisica = i + 2; 

            // REGLA 1: VALIDACIÓN CRUZADA DE ALTURAS (AC vs DE)
            String ordenAlturas = buscarValorExacto(registro, "a.alturas");
            String resultadoAlturas = buscarValorExacto(registro, "anexo alturas");

            boolean tieneOrdenAlturas = ordenAlturas.equalsIgnoreCase("X");
            boolean tieneResultadoAlturas = !resultadoAlturas.isEmpty() && !resultadoAlturas.equalsIgnoreCase("NO APLICA");

            if (tieneOrdenAlturas && !tieneResultadoAlturas) {
                registrarFallaCruzada(hallazgosExistentes, filaFisica, "Alturas", 
                    "Orden registrada ('X') pero carece de dictamen o anexo de resultado.");
            } else if (!tieneOrdenAlturas && tieneResultadoAlturas) {
                registrarFallaCruzada(hallazgosExistentes, filaFisica, "Alturas", 
                    "Existe un dictamen de alturas, pero no se registró la orden médica previa ('X').");
            }

            // REGLA 2: VALIDACIÓN CRUZADA DE ESPIROMETRÍA (Desambiguación)
            String ordenEspiro = buscarValorExacto(registro, "espirometria"); 
            String diagEspiro = buscarValorExacto(registro, "espirometria (2)");

            boolean tieneOrdenEspiro = ordenEspiro.equalsIgnoreCase("X");
            boolean tieneDiagEspiro = !diagEspiro.isEmpty();

            if (tieneOrdenEspiro && !tieneDiagEspiro) {
                registrarFallaCruzada(hallazgosExistentes, filaFisica, "Espirometría", 
                    "Orden de Espirometría presente ('X') en Columna Z, pero no hay diagnóstico en Columna CY.");
            } else if (!tieneOrdenEspiro && tieneDiagEspiro) {
                registrarFallaCruzada(hallazgosExistentes, filaFisica, "Espirometría", 
                    "Existe diagnóstico de Espirometría, pero carece de la orden de ejecución ('X').");
            }
        }
    }

    private String buscarValorExacto(Map<String, String> registro, String claveBuscada) {
        for (Map.Entry<String, String> entry : registro.entrySet()) {
            if (entry.getKey().toLowerCase().equals(claveBuscada.toLowerCase())) {
                return entry.getValue().trim();
            }
        }
        return "";
    }

    private void registrarFallaCruzada(List<AuditoriaSSTService.HallazgoAuditoria> hallazgos, int fila, String eje, String motivo) {
        hallazgos.add(new AuditoriaSSTService.HallazgoAuditoria(
                fila, 
                eje, 
                AuditoriaSSTService.TipoHallazgo.REVISION_MANUAL,
                "INCOHERENCIA CLÍNICA", 
                "", 
                List.of("Resolver en Excel de Origen"),
                motivo
        ));
    }
}