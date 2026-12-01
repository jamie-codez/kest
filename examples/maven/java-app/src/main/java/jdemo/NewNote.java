package jdemo;

import io.kest.validation.Min;
import io.kest.validation.NotBlank;

public record NewNote(@NotBlank String text, @Min(1) int priority) {}
