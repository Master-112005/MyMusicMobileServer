# Keep the R8 rules file present so release builds work if minification is
# enabled later. The app currently ships minifyEnabled=false.
-dontwarn org.slf4j.**
