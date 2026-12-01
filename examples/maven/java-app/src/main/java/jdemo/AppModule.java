package jdemo;

import io.kest.core.Module;
import io.kest.json.jackson.JacksonJsonModule;
import io.kest.validation.ValidationModule;

@Module(imports = {JacksonJsonModule.class, ValidationModule.class}, providers = Notes.class, controllers = NoteController.class)
public class AppModule {}
