FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src

COPY src/Pana.Contracts/Pana.Contracts.csproj src/Pana.Contracts/
COPY src/Pana.Server/Pana.Server.csproj src/Pana.Server/
RUN dotnet restore src/Pana.Server/Pana.Server.csproj

COPY src/Pana.Contracts/ src/Pana.Contracts/
COPY src/Pana.Server/ src/Pana.Server/
RUN dotnet publish src/Pana.Server/Pana.Server.csproj -c Release -o /app/publish /p:UseAppHost=false

FROM mcr.microsoft.com/dotnet/aspnet:10.0 AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /data /downloads /music \
    && chown -R $APP_UID:$APP_UID /data /downloads /music

WORKDIR /app
COPY --from=build --chown=$APP_UID:$APP_UID /app/publish .

USER $APP_UID

ENV ASPNETCORE_URLS=http://+:8080 \
    DOTNET_EnableDiagnostics=0 \
    TMPDIR=/tmp
EXPOSE 8080

ENTRYPOINT ["dotnet", "Pana.Server.dll"]
