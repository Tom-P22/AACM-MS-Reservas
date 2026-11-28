package cl.municipalidad.reservas.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.LocalDate;
import java.time.LocalTime;

public record DtoImplementoRequest(@NotNull @Positive Long idImplemento,
                                 @NotNull @Positive Integer cantidad,
                                 @NotNull LocalDate fecha,
                                 @NotNull LocalTime hora) {}
