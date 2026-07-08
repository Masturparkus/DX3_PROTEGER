package DX3.demo;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AuditoriaSSTService {

    public enum TipoHallazgo {
        SIN_CAMBIO,
        CORREGIDO,
        REVISION_MANUAL
    }

    public record HallazgoAuditoria(
            int fila, 
            String columna, 
            TipoHallazgo tipo, 
            String valorOriginal, 
            String valorSugerido,
            List<String> opcionesValidas,
            String descripcion
    ) {}

    private record ResultadoValidacionCampo(String valorFinal, TipoHallazgo tipo, String detalle) {}

    private record CampoCatalogo(
            String etiqueta,
            List<String> palabrasClaveColumna,
            List<String> valoresCanonicos,
            Map<String, String> aliasExactos,
            String valorPorDefectoSiVacio
    ) {}

    public record ResultadoAuditoria(
            List<Map<String, String>> filasCorregidas,
            List<HallazgoAuditoria> hallazgos,
            Map<String, String> columnasDetectadas
    ) {}

    private static final Map<String, CampoCatalogo> CATALOGOS = construirCatalogos();

    private static Map<String, CampoCatalogo> construirCatalogos() {
        Map<String, CampoCatalogo> mapa = new LinkedHashMap<>();

        mapa.put("consumo_alcohol", new CampoCatalogo(
                "Consumo de alcohol",
                List.of("consumo de alcohol", "alcohol"),
                List.of("No Consumidor", "Consumidor Actual", "Exconsumidor"),
                Map.of("EX CONSUMIDOR", "Exconsumidor", "EX-CONSUMIDOR", "Exconsumidor"),
                "NO REFIERE"
        ));

        mapa.put("consumo_cigarrillo", new CampoCatalogo(
                "Consumo de cigarrillo",
                List.of("consumo de cigarrillo", "cigarrillo", "tabaquismo"),
                List.of("No Consumidor", "Consumidor Actual", "Exconsumidor"),
                Map.of("EX CONSUMIDOR", "Exconsumidor", "EX-CONSUMIDOR", "Exconsumidor", "EXFUMADOR", "Exconsumidor", "EX FUMADOR", "Exconsumidor"),
                "NO REFIERE"
        ));

        mapa.put("consumo_sustancias", new CampoCatalogo(
                "Consumo de otras sustancias",
                List.of("otras sustancias", "sustancias psicoactivas", "consumo de sustancias"),
                List.of("Niega", "No Refiere"),
                Map.of("NO", "Niega"),
                "NO REFIERE"
        ));

        mapa.put("aptitud_alturas", new CampoCatalogo(
                "Aptitud trabajo en alturas",
                List.of("trabajo en alturas", "alturas"),
                List.of("APTO", "NO APTO"),
                Map.of(),
                null
        ));

        mapa.put("aptitud_crc", new CampoCatalogo(
                "Certificado de aptitud CRC",
                List.of("certificado de aptitud", "crc"),
                List.of("APTO", "NO APTO"),
                Map.of("APTO CON RESTRICCION", "APTO", "APTO CON RESTRICCIONES", "APTO"),
                null
        ));

        return mapa;
    }

    public ResultadoAuditoria auditar(List<Map<String, String>> filas, List<String> cabeceras) {
        List<Map<String, String>> filasCorregidas = new ArrayList<>();
        List<HallazgoAuditoria> hallazgos = new ArrayList<>();
        Map<String, String> columnaPorCampo = new LinkedHashMap<>();

        for (Map.Entry<String, CampoCatalogo> entry : CATALOGOS.entrySet()) {
            String[] palabrasClave = entry.getValue().palabrasClaveColumna().toArray(new String[0]);
            String columnaReal = localizarColumnaPorNombre(cabeceras, palabrasClave);
            if (columnaReal != null) {
                columnaPorCampo.put(entry.getKey(), columnaReal);
            }
        }

        for (int i = 0; i < filas.size(); i++) {
            int numeroFilaVisible = i + 2; 
            Map<String, String> original = filas.get(i);
            Map<String, String> corregida = new LinkedHashMap<>(original);

            for (Map.Entry<String, String> colEntry : columnaPorCampo.entrySet()) {
                String claveCampo = colEntry.getKey();
                String columnaReal = colEntry.getValue();
                CampoCatalogo catalogo = CATALOGOS.get(claveCampo);

                String valorOriginal = original.getOrDefault(columnaReal, "");
                ResultadoValidacionCampo resultado = validarValor(valorOriginal, catalogo);

                corregida.put(columnaReal, resultado.valorFinal());

                if (resultado.tipo() == TipoHallazgo.CORREGIDO) {
                    hallazgos.add(new HallazgoAuditoria(
                            numeroFilaVisible, columnaReal, TipoHallazgo.CORREGIDO,
                            valorOriginal, resultado.valorFinal(), catalogo.valoresCanonicos(),
                            "El motor heurístico ejecutó una corrección tipográfica determinista."
                    ));
                } else if (resultado.tipo() == TipoHallazgo.REVISION_MANUAL) {
                    hallazgos.add(new HallazgoAuditoria(
                            numeroFilaVisible, columnaReal, TipoHallazgo.REVISION_MANUAL,
                            valorOriginal, "", catalogo.valoresCanonicos(),
                            "Valor irreconocible o ambiguo. Se exige resolución manual del auditor."
                    ));
                }
            }
            filasCorregidas.add(corregida);
        }

        return new ResultadoAuditoria(filasCorregidas, hallazgos, columnaPorCampo);
    }

    private ResultadoValidacionCampo validarValor(String valorOriginal, CampoCatalogo catalogo) {
        String valorLimpio = (valorOriginal == null) ? "" : valorOriginal.trim();

        if (valorLimpio.isEmpty()) {
            String porDefecto = catalogo.valorPorDefectoSiVacio();
            return new ResultadoValidacionCampo(porDefecto != null ? porDefecto : "", TipoHallazgo.SIN_CAMBIO, "vacío");
        }

        String normalizado = normalizarTexto(valorLimpio);

        for (Map.Entry<String, String> alias : catalogo.aliasExactos().entrySet()) {
            if (normalizarTexto(alias.getKey()).equals(normalizado)) {
                return new ResultadoValidacionCampo(alias.getValue(), TipoHallazgo.SIN_CAMBIO, "alias");
            }
        }

        for (String canonico : catalogo.valoresCanonicos()) {
            if (normalizarTexto(canonico).equals(normalizado)) {
                return new ResultadoValidacionCampo(canonico, TipoHallazgo.SIN_CAMBIO, "exacto");
            }
        }

        List<String> candidatos = new ArrayList<>(catalogo.valoresCanonicos());
        candidatos.addAll(catalogo.aliasExactos().keySet());

        String mejorCandidato = null;
        int mejorDistancia = Integer.MAX_VALUE;

        for (String candidato : candidatos) {
            int distancia = distanciaLevenshtein(normalizado, normalizarTexto(candidato));
            if (distancia < mejorDistancia) {
                mejorDistancia = distancia;
                mejorCandidato = candidato;
            }
        }

        int umbral = umbralToleranciaPorLongitud(normalizado.length());

        if (mejorCandidato != null && mejorDistancia > 0 && mejorDistancia <= umbral) {
            String valorFinal = catalogo.aliasExactos().containsKey(mejorCandidato)
                    ? catalogo.aliasExactos().get(mejorCandidato)
                    : mejorCandidato;
            return new ResultadoValidacionCampo(valorFinal, TipoHallazgo.CORREGIDO, "distancia=" + mejorDistancia);
        }

        return new ResultadoValidacionCampo(valorLimpio, TipoHallazgo.REVISION_MANUAL, "sin_match");
    }

    private int umbralToleranciaPorLongitud(int longitudNormalizada) {
        return longitudNormalizada <= 8 ? 2 : 3;
    }

    private String localizarColumnaPorNombre(List<String> cabeceras, String... palabrasClave) {
        for (String palabraClave : palabrasClave) {
            String claveNormalizada = normalizarTexto(palabraClave);
            for (String cabecera : cabeceras) {
                if (normalizarTexto(cabecera).contains(claveNormalizada)) {
                    return cabecera;
                }
            }
        }
        return null;
    }

    private String normalizarTexto(String texto) {
        if (texto == null) return "";
        String sinTildes = Normalizer.normalize(texto, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return sinTildes.toUpperCase().trim().replaceAll("\\s+", " ");
    }

    private int distanciaLevenshtein(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) dp[i][0] = i;
        for (int j = 0; j <= b.length(); j++) dp[0][j] = j;

        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int costoSustitucion = (a.charAt(i - 1) == b.charAt(j - 1)) ? 0 : 1;
                dp[i][j] = Math.min(
                        Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                        dp[i - 1][j - 1] + costoSustitucion
                );
            }
        }
        return dp[a.length()][b.length()];
    }
}
